import Foundation

/// One message sent to a chat model, optionally with an image (base64, no data: prefix).
public struct AssistMessage: Equatable, Sendable {
    public enum Role: String, Sendable { case system, user, assistant }

    public var role: Role
    public var text: String
    public var imageBase64: String?
    public var imageMime: String?

    public init(_ role: Role, _ text: String, imageBase64: String? = nil, imageMime: String? = nil) {
        self.role = role
        self.text = text
        self.imageBase64 = imageBase64
        self.imageMime = imageMime
    }
}

/// The desktop app's prompts, word for word. The files come from the Android app's assets
/// (app/src/main/assets/desktop), which tools/sync-desktop-prompts.js copies from the desktop
/// sources. Never edit them by hand.
public struct DesktopPrompts: Sendable {
    public var system: String
    public var vision: String
    public var searchDecision: String
    public var webNotes: String
    public var sessionAnalysis: String
    public var resumeBlock: String
    /// Skill name (file name without .md) to its prompt
    public var skills: [String: String]

    public init(system: String, vision: String, searchDecision: String, webNotes: String,
                sessionAnalysis: String, resumeBlock: String, skills: [String: String] = [:]) {
        self.system = system
        self.vision = vision
        self.searchDecision = searchDecision
        self.webNotes = webNotes
        self.sessionAnalysis = sessionAnalysis
        self.resumeBlock = resumeBlock
        self.skills = skills
    }

    /// Reads the prompt folder (the "desktop" folder with a "skills" folder inside).
    public static func load(from folder: URL) throws -> DesktopPrompts {
        func read(_ name: String) throws -> String {
            try String(contentsOf: folder.appendingPathComponent(name), encoding: .utf8)
        }
        var skills: [String: String] = [:]
        let skillDir = folder.appendingPathComponent("skills")
        if let files = try? FileManager.default.contentsOfDirectory(at: skillDir, includingPropertiesForKeys: nil) {
            for file in files where file.pathExtension == "md" {
                skills[file.deletingPathExtension().lastPathComponent] = try String(contentsOf: file, encoding: .utf8)
            }
        }
        return DesktopPrompts(
            system: try read("system_prompt.md"),
            vision: try read("vision_instruction.md"),
            searchDecision: try read("search_decision.md"),
            webNotes: try read("web_notes.md"),
            sessionAnalysis: try read("session_analysis.md"),
            resumeBlock: try read("resume_block.md"),
            skills: skills
        )
    }
}

/// What the user set up for answers: the desktop's custom prompt, Resume and JD panels.
public struct AssistContext: Sendable {
    public var customPrompt: String
    public var resume: String
    public var jobDescription: String
    public var skillPrompt: String
    public var webSearch: Bool

    public init(customPrompt: String = "", resume: String = "", jobDescription: String = "",
                skillPrompt: String = "", webSearch: Bool = false) {
        self.customPrompt = customPrompt
        self.resume = resume
        self.jobDescription = jobDescription
        self.skillPrompt = skillPrompt
        self.webSearch = webSearch
    }
}

/// A web search result, from DeepSeek's search endpoint.
public struct WebResult: Equatable, Sendable {
    public var title: String
    public var url: String
    public var siteName: String
    public var date: String?
    public var summary: String
    public var score: Double

    public init(title: String, url: String, siteName: String, date: String?, summary: String, score: Double) {
        self.title = title
        self.url = url
        self.siteName = siteName
        self.date = date
        self.summary = summary
        self.score = score
    }
}

/// Entry kinds of the session transcript, the same three as the desktop app.
public enum TranscriptKind: String, Codable, Sendable {
    case question = "QUESTION"
    case answer = "ANSWER SHOWN"
    case myAnswer = "MY ANSWER (spoken)"

    public var label: String { rawValue }
}

public struct TranscriptEntry: Codable, Equatable, Sendable {
    public var kind: TranscriptKind
    public var text: String
    public var atMillis: Int64
    public var fromImage: Bool

    public init(kind: TranscriptKind, text: String, atMillis: Int64, fromImage: Bool = false) {
        self.kind = kind
        self.text = text
        self.atMillis = atMillis
        self.fromImage = fromImage
    }
}

/// OpenAI-compatible cloud backends used for answers.
public enum CloudProvider: String, Codable, Sendable {
    case deepSeek = "DeepSeek"
    case openRouter = "OpenRouter"

    public var label: String { rawValue }
}

/// Cloud speech-to-text services.
public enum SpeechService: String, Codable, Sendable { case groq, cartesia, openRouter }

/// One cloud model in the answer chain. Steps are tried in order.
public struct CloudModelStep: Equatable, Sendable {
    public var provider: CloudProvider
    public var model: String
    public var enabled: Bool

    public init(_ provider: CloudProvider, _ model: String, enabled: Bool = true) {
        self.provider = provider
        self.model = model
        self.enabled = enabled
    }

    /// Display name, e.g. "claude-haiku-5.5 (OpenRouter)".
    public var label: String {
        let short = model.split(separator: "/").last.map(String.init) ?? model
        return "\(short) (\(provider.label))"
    }
}

/// Keys and the model chain. Keys come from the Keychain at run time; none are built in.
public struct AssistSettings: Sendable {
    public static let deepSeekModel = "deepseek-flash"
    public static let haikuModel = "anthropic/claude-haiku-5.5"
    public static let lunaModel = "openai/gpt-6-luna"
    public static let groqModel = "whisper-large-v3-turbo"

    public static let defaultChain = [
        CloudModelStep(.deepSeek, deepSeekModel),
        CloudModelStep(.openRouter, haikuModel),
        CloudModelStep(.openRouter, lunaModel)
    ]

    public var chain: [CloudModelStep]
    public var deepSeekKey: String
    public var openRouterKey: String
    public var groqKey: String
    public var cartesiaKey: String
    /// Which cloud speech service is asked first
    public var speechFirst: SpeechService

    public init(chain: [CloudModelStep] = AssistSettings.defaultChain, deepSeekKey: String = "",
                openRouterKey: String = "", groqKey: String = "",
                cartesiaKey: String = "", speechFirst: SpeechService = .groq) {
        self.chain = chain
        self.deepSeekKey = deepSeekKey
        self.openRouterKey = openRouterKey
        self.groqKey = groqKey
        self.cartesiaKey = cartesiaKey
        self.speechFirst = speechFirst
    }

    /// The speech services that have a key, in the order to try them. OpenRouter is always last.
    public var speechOrder: [SpeechService] {
        let order: [SpeechService] = speechFirst == .cartesia ? [.cartesia, .groq, .openRouter] : [.groq, .cartesia, .openRouter]
        return order.filter { !speechKey($0).isEmpty }
    }

    public func speechKey(_ service: SpeechService) -> String {
        switch service {
        case .groq: return groqKey.trimmed
        case .cartesia: return cartesiaKey.trimmed
        case .openRouter: return openRouterKey.trimmed
        }
    }

    public func key(for provider: CloudProvider) -> String {
        switch provider {
        case .deepSeek: return deepSeekKey.trimmingCharacters(in: .whitespacesAndNewlines)
        case .openRouter: return openRouterKey.trimmingCharacters(in: .whitespacesAndNewlines)
        }
    }

    /// Steps that can actually run: enabled and with a key.
    public var runnableSteps: [CloudModelStep] {
        chain.filter { $0.enabled && !$0.model.isEmpty && !key(for: $0.provider).isEmpty }
    }
}

/// Progress of one answer.
public enum ChainEvent: Equatable, Sendable {
    /// A model started answering; earlier text (if any) should be discarded.
    case source(String)
    /// More text.
    case delta(String)
}

/// Every model failed before producing text, or one failed after text was shown.
public struct ChainError: LocalizedError, Sendable {
    public var message: String
    /// True when text already reached the caller, so no fallback follows
    public var emittedAny: Bool

    public init(_ message: String, emittedAny: Bool = false) {
        self.message = message
        self.emittedAny = emittedAny
    }

    public var errorDescription: String? { message }
}
