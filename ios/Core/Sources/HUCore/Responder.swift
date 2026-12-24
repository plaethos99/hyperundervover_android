import Foundation

public typealias EventStream = AsyncThrowingStream<ChainEvent, Error>

/// The answers an interview session asks for. Separate so the engine can be tested without a network.
public protocol InterviewAnswers: Sendable {
    func voice(_ question: String, history: [AssistMessage]) -> EventStream
    func typed(_ question: String) -> EventStream
    func image(base64: String, mime: String, userPrompt: String, fromCamera: Bool, history: [AssistMessage]) -> EventStream
}

/// Runs the ordered model chain. A step that fails or stays silent hands over to the next; a step
/// that fails after text was shown ends the run, so two answers are never spliced together.
struct CloudChain: Sendable {
    let chat: ChatClient
    let firstTokenTimeout: Double

    typealias Emit = @Sendable (ChainEvent) -> Void

    func run(_ settings: AssistSettings, emit: Emit, body: (CloudModelStep) -> ChatBody) async throws {
        var failures: [String] = []
        for step in settings.runnableSteps {
            emit(.source(step.label))
            var gotText = false
            do {
                let stream = Self.limitFirstToken(
                    chat.stream(provider: step.provider, apiKey: settings.key(for: step.provider), body: body(step)),
                    seconds: firstTokenTimeout
                )
                for try await text in stream {
                    gotText = true
                    emit(.delta(text))
                }
                try Task.checkCancellation()
                if gotText { return }
                failures.append("\(step.label): empty response")
            } catch {
                try Task.checkCancellation()
                if gotText {
                    throw ChainError("\(step.label) stopped mid-reply: \(error.localizedDescription)", emittedAny: true)
                }
                failures.append("\(step.label): \(error.localizedDescription)")
            }
        }
        throw ChainError(failures.isEmpty ? "No model is set up. Add a DeepSeek key in Settings." : failures.joined(separator: "\n"))
    }

    private actor Flag {
        private(set) var isSet = false
        func set() { isSet = true }
    }

    /// The same stream, but it fails when nothing arrives within `seconds`.
    static func limitFirstToken(_ source: AsyncThrowingStream<String, Error>, seconds: Double) -> AsyncThrowingStream<String, Error> {
        AsyncThrowingStream { continuation in
            let started = Flag()
            let reader = Task {
                do {
                    for try await text in source {
                        await started.set()
                        continuation.yield(text)
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            let watchdog = Task {
                try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
                if await !started.isSet {
                    continuation.finish(throwing: HttpError(message: "no response within \(Int(seconds))s"))
                }
            }
            continuation.onTermination = { _ in
                reader.cancel()
                watchdog.cancel()
            }
        }
    }
}

/// Sends every request the way the desktop's ModelRouter does: same prompts, temperatures and
/// token limits. When web search is on, a "From the web" section is added to the same reply.
public final class AssistResponder: InterviewAnswers {
    public typealias Search = @Sendable (_ query: String, _ question: String, _ key: String) async throws -> [WebResult]

    // The desktop's values
    static let voiceTemperature = 0.5
    static let voiceMaxTokens = 8000
    static let defaultTemperature = 0.2
    static let defaultMaxTokens = 8192
    static let analysisMaxTokens = 3000
    static let decisionMaxTokens = 40
    static let webNotesMaxTokens = 450
    static let planWait = 2.5

    private let chat: ChatClient
    private let search: Search
    private let prompts: DesktopPrompts
    private let settings: @Sendable () async -> AssistSettings
    private let context: @Sendable () async -> AssistContext
    private let chain: CloudChain
    private let meetChain: CloudChain

    public init(chat: ChatClient, search: @escaping Search, prompts: DesktopPrompts,
                settings: @escaping @Sendable () async -> AssistSettings,
                context: @escaping @Sendable () async -> AssistContext) {
        self.chat = chat
        self.search = search
        self.prompts = prompts
        self.settings = settings
        self.context = context
        // Images and the long system prompt can start slower than a Meet reply.
        chain = CloudChain(chat: chat, firstTokenTimeout: 20)
        meetChain = CloudChain(chat: chat, firstTokenTimeout: 8)
    }

    public func voice(_ question: String, history: [AssistMessage]) -> EventStream {
        events { emit in
            let ctx = await self.context()
            try await self.answerWithWeb(
                ctx, question, system: AssistPrompts.interviewSystem(self.prompts, ctx), history: history,
                temperature: Self.voiceTemperature, maxTokens: Self.voiceMaxTokens, emit: emit
            )
        }
    }

    public func typed(_ question: String) -> EventStream {
        events { emit in
            let ctx = await self.context()
            try await self.answerWithWeb(
                ctx, question, system: AssistPrompts.interviewSystem(self.prompts, ctx), history: [],
                temperature: Self.defaultTemperature, maxTokens: Self.defaultMaxTokens, emit: emit
            )
        }
    }

    public func image(base64: String, mime: String, userPrompt: String, fromCamera: Bool,
                      history: [AssistMessage]) -> EventStream {
        events { emit in
            let ctx = await self.context()
            let instruction = AssistPrompts.visionInstruction(self.prompts, ctx, userPrompt: userPrompt, fromCamera: fromCamera)
            var messages = Self.conversation(AssistPrompts.plainSystem(self.prompts, ctx), history)
            messages.append(AssistMessage(.user, instruction, imageBase64: base64, imageMime: mime))
            let answer = try await self.stream(messages, temperature: Self.defaultTemperature,
                                               maxTokens: Self.defaultMaxTokens, emit: emit)
            // A screenshot has no question text until it is answered, so the decision uses the answer.
            if ctx.webSearch, let results = await self.planWeb(userPrompt, answer) {
                await self.streamWebSection(userPrompt, answer, results, emit: emit)
            }
        }
    }

    /// AI chat: history, no persona.
    public func chat(_ text: String, history: [AssistMessage]) -> EventStream {
        events { emit in
            let ctx = await self.context()
            try await self.answerWithWeb(
                ctx, text, system: AssistPrompts.plainSystem(self.prompts, ctx), history: history,
                temperature: Self.defaultTemperature, maxTokens: Self.defaultMaxTokens, emit: emit
            )
        }
    }

    /// The Analyze button: an interview-coach report on the whole session.
    public func analyze(_ entries: [TranscriptEntry]) -> EventStream {
        events { emit in
            let messages = [
                AssistMessage(.system, self.prompts.sessionAnalysis),
                AssistMessage(.user, TranscriptText.forAnalysis(entries))
            ]
            _ = try await self.stream(messages, temperature: Self.defaultTemperature,
                                      maxTokens: Self.analysisMaxTokens, emit: emit)
        }
    }

    /// Meet mode's Answer button: a short reply to say out loud.
    public func meet(_ prompt: MeetPrompt) -> EventStream {
        events { emit in
            try await self.meetChain.run(await self.settings(), emit: emit) { step in
                .meet(step.provider, model: step.model, prompt: prompt, maxTokens: MeetPromptBuilder.maxTokens)
            }
        }
    }

    // MARK: - Internals

    private func events(_ body: @escaping @Sendable (@escaping CloudChain.Emit) async throws -> Void) -> EventStream {
        EventStream { continuation in
            let task = Task {
                do {
                    try await body { continuation.yield($0) }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    private static func conversation(_ system: String?, _ history: [AssistMessage]) -> [AssistMessage] {
        var messages: [AssistMessage] = []
        if let system, !system.isEmpty { messages.append(AssistMessage(.system, system)) }
        return messages + history.filter { !$0.text.isBlank }
    }

    private final class Collected: @unchecked Sendable {
        private let lock = NSLock()
        private var text = ""
        func add(_ more: String) { lock.lock(); text += more; lock.unlock() }
        var value: String { lock.lock(); defer { lock.unlock() }; return text }
    }

    /// Streams from the chain and returns the full answer.
    private func stream(_ messages: [AssistMessage], temperature: Double, maxTokens: Int,
                        emit: @escaping CloudChain.Emit) async throws -> String {
        let answer = Collected()
        let forward: CloudChain.Emit = { event in
            if case .delta(let text) = event { answer.add(text) }
            emit(event)
        }
        try await chain.run(await settings(), emit: forward) { step in
            .messages(step.provider, model: step.model, messages: messages, temperature: temperature, maxTokens: maxTokens)
        }
        return answer.value
    }

    private func answerWithWeb(_ ctx: AssistContext, _ question: String, system: String?, history: [AssistMessage],
                               temperature: Double, maxTokens: Int, emit: @escaping CloudChain.Emit) async throws {
        let messages = Self.conversation(system, history)
            + [AssistMessage(.user, AssistPrompts.withJobDescription(question, ctx))]
        // Started before the answer so the search is back by the time it ends
        let plan = ctx.webSearch ? Task { await self.planWeb(question, "") } : nil
        defer { plan?.cancel() }
        let answer = try await stream(messages, temperature: temperature, maxTokens: maxTokens, emit: emit)
        guard let plan, let ready = await value(of: plan, within: Self.planWait), let results = ready else { return }
        await streamWebSection(question, answer, results, emit: emit)
    }

    /// Asks the model whether the question needs the web and runs the search. Nil means no section.
    private func planWeb(_ question: String, _ answer: String) async -> [WebResult]? {
        let key = await settings().key(for: .deepSeek)
        if key.isEmpty { return nil }
        do {
            let body = ChatBody.messages(.deepSeek, model: AssistSettings.deepSeekModel, messages: [
                AssistMessage(.system, prompts.searchDecision),
                AssistMessage(.user, WebNotes.decisionInput(question: question, answer: answer))
            ], temperature: 0, maxTokens: Self.decisionMaxTokens)
            var decision = ""
            for try await text in chat.stream(provider: .deepSeek, apiKey: key, body: body) { decision += text }
            guard let query = WebNotes.parseDecision(decision) else { return nil }
            let found = try await search(WebNotes.clip(query), WebNotes.clip(question.isBlank ? query : question), key)
            let results = WebNotes.usableResults(found)
            return results.isEmpty ? nil : results
        } catch {
            return nil
        }
    }

    /// Any failure here leaves the answer above untouched.
    private func streamWebSection(_ question: String, _ answer: String, _ results: [WebResult],
                                  emit: CloudChain.Emit) async {
        let key = await settings().key(for: .deepSeek)
        let answerWords = WebNotes.contentWords(answer)
        // What the line must stay within: the question, or for a screenshot the answer
        let scope = question.isBlank ? answer : question.trimmed
        var kept: [String] = []
        var buffer = ""
        var discarded = false

        func takeLine(_ raw: String) {
            guard !discarded, let line = WebNotes.cleanLine(raw) else { return }
            if WebNotes.isNone(line) {
                discarded = true
                return
            }
            guard WebNotes.keep(line, scope: scope, answerWords: answerWords, results: results) else { return }
            emit(.delta("\(kept.isEmpty ? WebNotes.header : "\n")- \(line)"))
            kept.append(line)
        }

        do {
            let body = ChatBody.messages(.deepSeek, model: AssistSettings.deepSeekModel, messages: [
                AssistMessage(.system, prompts.webNotes),
                AssistMessage(.user, WebNotes.notesInput(question: question, answer: answer, results: results))
            ], temperature: 0, maxTokens: Self.webNotesMaxTokens)
            for try await chunk in chat.stream(provider: .deepSeek, apiKey: key, body: body) {
                buffer += chunk
                var lines = buffer.components(separatedBy: "\n")
                buffer = lines.removeLast()
                lines.forEach(takeLine)
            }
            takeLine(buffer)
            if !kept.isEmpty {
                emit(.delta(WebNotes.formatSources(kept.joined(separator: "\n"), results: results)))
            }
        } catch {
            // Whatever was already added stays; the answer above is intact.
        }
    }
}
