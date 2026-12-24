import Foundation

/// Streams text from a chat model. Tests pass their own.
public protocol ChatClient: Sendable {
    func stream(provider: CloudProvider, apiKey: String, body: ChatBody) -> AsyncThrowingStream<String, Error>
}

/// A chat request body as JSON, built the same way as the Android app's.
public struct ChatBody: Sendable {
    public let json: Data

    /// A full conversation, for Interview mode, analysis and web notes.
    public static func messages(_ provider: CloudProvider, model: String, messages: [AssistMessage],
                                temperature: Double, maxTokens: Int) -> ChatBody {
        var body: [String: Any] = [
            "model": model,
            "stream": true,
            "max_tokens": maxTokens,
            "temperature": temperature,
            "messages": messages.map(encode)
        ]
        addProviderOptions(provider, &body)
        return ChatBody(body)
    }

    /// One Meet mode Answer press.
    public static func meet(_ provider: CloudProvider, model: String, prompt: MeetPrompt, maxTokens: Int) -> ChatBody {
        var content: Any = prompt.user
        // Anthropic models only cache with explicit breakpoints: mark the end of the transcript.
        if provider == .openRouter, model.hasPrefix("anthropic/"), !prompt.stablePrefix.isEmpty,
           prompt.user.hasPrefix(prompt.stablePrefix) {
            var parts: [[String: Any]] = [
                ["type": "text", "text": prompt.stablePrefix, "cache_control": ["type": "ephemeral"]]
            ]
            let rest = String(prompt.user.dropFirst(prompt.stablePrefix.count))
            if !rest.isEmpty { parts.append(["type": "text", "text": rest]) }
            content = parts
        }
        var body: [String: Any] = [
            "model": model,
            "stream": true,
            "max_tokens": maxTokens,
            "messages": [["role": "system", "content": prompt.system], ["role": "user", "content": content]]
        ]
        if provider == .deepSeek { body["temperature"] = 0.3 }
        addProviderOptions(provider, &body)
        return ChatBody(body)
    }

    private init(_ body: [String: Any]) {
        json = (try? JSONSerialization.data(withJSONObject: body)) ?? Data()
    }

    private static func addProviderOptions(_ provider: CloudProvider, _ body: inout [String: Any]) {
        switch provider {
        case .openRouter:
            body["reasoning"] = ["effort": "none", "exclude": true] as [String: Any]
            body["provider"] = ["sort": "latency", "allow_fallbacks": true] as [String: Any]
        case .deepSeek:
            // flash thinks by default, about 11 s before the first word.
            body["thinking"] = ["type": "disabled"]
        }
    }

    private static func encode(_ message: AssistMessage) -> [String: Any] {
        guard let image = message.imageBase64 else {
            return ["role": message.role.rawValue, "content": message.text]
        }
        let url = "data:\(message.imageMime ?? "image/jpeg");base64,\(image)"
        let parts: [[String: Any]] = [
            ["type": "text", "text": message.text],
            ["type": "image_url", "image_url": ["url": url]]
        ]
        return ["role": message.role.rawValue, "content": parts]
    }
}

public struct HttpError: LocalizedError, Sendable {
    public var message: String
    public var errorDescription: String? { message }
}

/// One parsed server-sent event line.
struct SseChunk: Equatable {
    var content: String?
    var error: String?
    var done = false

    /// Nil for blank lines, keep-alive comments and unparseable data.
    static func parse(_ raw: String) -> SseChunk? {
        let line = raw.trimmed
        guard line.hasPrefix("data:") else { return nil }
        let data = String(line.dropFirst(5)).trimmed
        if data == "[DONE]" { return SseChunk(done: true) }
        guard let json = jsonObject(Data(data.utf8)) else { return nil }
        if let error = json["error"] as? [String: Any] {
            return SseChunk(error: error["message"] as? String ?? "\(error)")
        }
        // Only visible content; reasoning deltas are skipped.
        let choice = (json["choices"] as? [[String: Any]])?.first
        let text = (choice?["delta"] as? [String: Any])?["content"] as? String
        return SseChunk(content: text?.isEmpty == false ? text : nil)
    }
}

func jsonObject(_ data: Data) -> [String: Any]? {
    (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
}

/// The real services, over HTTPS.
public struct CloudServices: ChatClient {
    static let groq = "https://api.groq.com/openai/v1"
    static let cartesia = "https://api.cartesia.ai"
    static let deepSeek = "https://api.deepseek.com"
    static let openRouter = "https://openrouter.ai/api/v1"
    static let openRouterSpeechModel = "openai/whisper-large-v3-turbo"

    public init() {}

    private static func request(_ url: String, key: String, timeout: Double, type: String = "application/json") -> URLRequest {
        var request = URLRequest(url: URL(string: url)!)
        request.httpMethod = "POST"
        request.timeoutInterval = timeout
        request.setValue("Bearer \(key.trimmed)", forHTTPHeaderField: "Authorization")
        request.setValue(type, forHTTPHeaderField: "Content-Type")
        return request
    }

    public func stream(provider: CloudProvider, apiKey: String, body: ChatBody) -> AsyncThrowingStream<String, Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    let base = provider == .deepSeek ? Self.deepSeek : Self.openRouter
                    var request = Self.request("\(base)/chat/completions", key: apiKey, timeout: 60)
                    request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
                    if provider == .openRouter { request.setValue("HyperUndercover", forHTTPHeaderField: "X-Title") }
                    request.httpBody = body.json
                    let (bytes, response) = try await URLSession.shared.bytes(for: request)
                    let status = (response as? HTTPURLResponse)?.statusCode ?? 0
                    guard (200..<300).contains(status) else {
                        var text = ""
                        for try await line in bytes.lines { text += line; if text.count > 4000 { break } }
                        throw HttpError(message: Self.describe(provider.label, status, Data(text.utf8)))
                    }
                    for try await line in bytes.lines {
                        guard let chunk = SseChunk.parse(line) else { continue }
                        if let error = chunk.error { throw HttpError(message: error) }
                        if let content = chunk.content { continuation.yield(content) }
                        if chunk.done { break }
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    static func describe(_ service: String, _ status: Int, _ body: Data) -> String {
        let hint: String
        switch status {
        case 401, 403: hint = " (check the \(service) API key)"
        case 402: hint = " (out of \(service) credit)"
        case 429: hint = " (rate limited)"
        default: hint = ""
        }
        let detail = (jsonObject(body)?["error"] as? [String: Any])?["message"] as? String
        return "\(service) returned HTTP \(status)\(hint)" + (detail.map { ": \($0)" } ?? "")
    }

    /// Runs a speech request and returns its "text".
    private static func speech(_ request: URLRequest, service: String) async throws -> String {
        let (data, response) = try await URLSession.shared.data(for: request)
        let http = response as? HTTPURLResponse
        let status = http?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            throw SttError(describe(service, status, data), retryable: status == 429 || status >= 500,
                           retryAfterSeconds: http?.value(forHTTPHeaderField: "retry-after").flatMap(Double.init))
        }
        return (jsonObject(data)?["text"] as? String ?? "").trimmed
    }

    /// Sends one clip to the given service.
    public static func transcribe(_ service: SpeechService, _ wav: Data, key: String) async throws -> String {
        switch service {
        case .groq:
            return try await speech(form(
                "\(groq)/audio/transcriptions", wav, key: key,
                fields: [("model", AssistSettings.groqModel), ("response_format", "json"), ("temperature", "0"), ("language", "en")]
            ), service: "Groq")
        case .cartesia:
            var request = form("\(cartesia)/stt", wav, key: key, fields: [("model", "ink-whisper"), ("language", "en")])
            request.setValue("2026-08-14", forHTTPHeaderField: "Cartesia-Version")
            return try await speech(request, service: "Cartesia")
        case .openRouter:
            return try await openRouterTranscribe(wav, key: key)
        }
    }

    /// An upload form with the audio and some fields.
    static func form(_ url: String, _ wav: Data, key: String, fields: [(String, String)]) -> URLRequest {
        let boundary = "----HyperUndercover\(UUID().uuidString)"
        var body = Data()
        func add(_ text: String) { body.append(Data(text.utf8)) }
        add("--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\nContent-Type: audio/wav\r\n\r\n")
        body.append(wav)
        add("\r\n")
        for (name, value) in fields {
            add("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n")
        }
        add("--\(boundary)--\r\n")
        var request = Self.request(url, key: key, timeout: 60,
                              type: "multipart/form-data; boundary=\(boundary)")
        request.httpBody = body
        return request
    }

    private static func openRouterTranscribe(_ wav: Data, key: String) async throws -> String {
        var request = Self.request("\(openRouter)/audio/transcriptions", key: key, timeout: 30)
        let body: [String: Any] = [
            "model": openRouterSpeechModel,
            "input_audio": ["data": wav.base64EncodedString(), "format": "wav"],
            "temperature": 0,
            "language": "en"
        ]
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        return try await speech(request, service: "OpenRouter")
    }

    /// DeepSeek's search endpoint, with the same key as chat.
    public static func webSearch(query: String, question: String, key: String) async throws -> [WebResult] {
        var request = Self.request("\(deepSeek)/v1/tools/search", key: key, timeout: 8)
        var body: [String: Any] = ["query": query, "count": WebNotes.maxResults]
        if !question.isBlank { body["ori_question"] = question }
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else { throw HttpError(message: describe("DeepSeek", status, data)) }
        return parseSearch(data)
    }

    static func parseSearch(_ data: Data) -> [WebResult] {
        let items = jsonObject(data)?["results"] as? [[String: Any]] ?? []
        return items.compactMap { item in
            func text(_ name: String) -> String { item[name] as? String ?? "" }
            let summary = text("summary").isEmpty ? text("snippet") : text("summary")
            if text("url").isEmpty || summary.isEmpty { return nil }
            let site = text("site_name")
            let title = text("title").isEmpty ? (site.isEmpty ? text("url") : site) : text("title")
            return WebResult(title: title, url: text("url"), siteName: site,
                             date: text("date").isEmpty ? nil : text("date"), summary: summary,
                             score: (item["rerank_score"] as? NSNumber)?.doubleValue ?? 0)
        }
    }
}
