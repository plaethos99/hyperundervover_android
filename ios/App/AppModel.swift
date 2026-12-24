import Foundation
import HUCore
import Security

/// API keys, in the iPhone's Keychain. They never leave this phone except to their own service.
enum KeyStore {
    enum Key: String, CaseIterable { case groq, cartesia, deepSeek, openRouter }

    private static func query(_ key: Key) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "HyperUndercover",
            kSecAttrAccount as String: key.rawValue
        ]
    }

    static func read(_ key: Key) -> String {
        var query = query(key)
        query[kSecReturnData as String] = true
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return "" }
        return String(data: data, encoding: .utf8) ?? ""
    }

    /// False when the Keychain refused to save.
    static func save(_ key: Key, _ value: String) -> Bool {
        SecItemDelete(query(key) as CFDictionary)
        if value.isEmpty { return true }
        var item = query(key)
        item[kSecValueData as String] = Data(value.utf8)
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }
}

/// A finished Interview or Meet session.
struct SavedSession: Codable, Identifiable {
    var id = UUID()
    var title: String
    var startedAt: Date
    var isMeeting: Bool
    var entries: [TranscriptEntry] = []
    var analysis: String?
}

/// Sessions as one JSON file each, inside the app's private folder.
@MainActor
final class SessionStore: ObservableObject {
    @Published private(set) var sessions: [SavedSession] = []
    private let folder: URL

    init() {
        folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("sessions")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        sessions = files.compactMap { try? JSONDecoder().decode(SavedSession.self, from: Data(contentsOf: $0)) }
            .sorted { $0.startedAt > $1.startedAt }
    }

    private func file(_ id: UUID) -> URL { folder.appendingPathComponent("\(id.uuidString).json") }

    func save(_ session: SavedSession) {
        if let index = sessions.firstIndex(where: { $0.id == session.id }) {
            sessions[index] = session
        } else {
            sessions.insert(session, at: 0)
        }
        try? JSONEncoder().encode(session).write(to: file(session.id), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func delete(_ id: UUID) {
        sessions.removeAll { $0.id == id }
        try? FileManager.default.removeItem(at: file(id))
    }
}

/// Everything the user set up, and the services built from it.
@MainActor
final class AppModel: ObservableObject {
    private let defaults = UserDefaults.standard

    @Published var resume: String { didSet { defaults.set(resume, forKey: "resume") } }
    @Published var jobDescription: String { didSet { defaults.set(jobDescription, forKey: "jobDescription") } }
    @Published var customPrompt: String { didSet { defaults.set(customPrompt, forKey: "customPrompt") } }
    @Published var skill: String { didSet { defaults.set(skill, forKey: "skill") } }
    @Published var webSearch: Bool { didSet { defaults.set(webSearch, forKey: "webSearch") } }
    @Published var voiceMode: VoiceMode { didSet { defaults.set(voiceMode.rawValue, forKey: "voiceMode") } }
    @Published var speechFirst: SpeechService { didSet { defaults.set(speechFirst.rawValue, forKey: "speechFirst") } }
    @Published var brief: MeetingBrief {
        didSet { defaults.set(try? JSONEncoder().encode(brief), forKey: "brief") }
    }
    @Published private(set) var keys: [KeyStore.Key: String] = [:]
    @Published private(set) var keyProblem: String?

    let sessions = SessionStore()
    let prompts: DesktopPrompts
    let promptError: String?

    init() {
        resume = defaults.string(forKey: "resume") ?? ""
        jobDescription = defaults.string(forKey: "jobDescription") ?? ""
        customPrompt = defaults.string(forKey: "customPrompt") ?? ""
        skill = defaults.string(forKey: "skill") ?? ""
        webSearch = defaults.bool(forKey: "webSearch")
        voiceMode = VoiceMode(rawValue: defaults.string(forKey: "voiceMode") ?? "") ?? .auto
        speechFirst = SpeechService(rawValue: defaults.string(forKey: "speechFirst") ?? "") ?? .groq
        brief = defaults.data(forKey: "brief").flatMap { try? JSONDecoder().decode(MeetingBrief.self, from: $0) } ?? MeetingBrief()
        do {
            prompts = try DesktopPrompts.load(from: Bundle.main.bundleURL.appendingPathComponent("desktop"))
            promptError = nil
        } catch {
            prompts = DesktopPrompts(system: "", vision: "", searchDecision: "", webNotes: "", sessionAnalysis: "", resumeBlock: "")
            promptError = error.localizedDescription
        }
        for key in KeyStore.Key.allCases { keys[key] = KeyStore.read(key) }
    }

    func setKey(_ key: KeyStore.Key, _ value: String) {
        let clean = value.trimmingCharacters(in: .whitespacesAndNewlines)
        keys[key] = clean
        keyProblem = KeyStore.save(key, clean) ? nil
            : "The iPhone refused to save the key. It will work until you close the app."
    }

    private func has(_ key: KeyStore.Key) -> Bool { !(keys[key] ?? "").isEmpty }

    var setupProblem: String? {
        if settings.speechOrder.isEmpty { return "Add a Groq or Cartesia key so the app can hear" }
        if !has(.deepSeek) && !has(.openRouter) { return "Add a DeepSeek key so the app can answer" }
        return nil
    }

    var settings: AssistSettings {
        AssistSettings(deepSeekKey: keys[.deepSeek] ?? "", openRouterKey: keys[.openRouter] ?? "", groqKey: keys[.groq] ?? "",
                       cartesiaKey: keys[.cartesia] ?? "", speechFirst: speechFirst)
    }

    var context: AssistContext {
        AssistContext(customPrompt: customPrompt, resume: resume, jobDescription: jobDescription,
                      skillPrompt: prompts.skills[skill] ?? "", webSearch: webSearch)
    }

    lazy var responder = AssistResponder(
        chat: CloudServices(),
        search: { try await CloudServices.webSearch(query: $0, question: $1, key: $2) },
        prompts: prompts,
        settings: { [unowned self] in await self.settings },
        context: { [unowned self] in await self.context }
    )

    private var speechBackends: [SttBackend] {
        let settings = self.settings
        return settings.speechOrder.map { service in
            let key = settings.speechKey(service)
            return { wav in try await CloudServices.transcribe(service, wav, key: key) }
        }
    }

    private func primarySpeech() -> SttBackend? { speechBackends.first }

    private func backupSpeech() -> SttBackend? { firstWorking(Array(speechBackends.dropFirst())) }

    private lazy var transcriber = FailoverTranscriber(
        primary: { [unowned self] () async -> SttBackend? in await self.primarySpeech() },
        backup: { [unowned self] () async -> SttBackend? in await self.backupSpeech() }
    )

    var transcribe: InterviewEngine.Transcribe {
        let transcriber = self.transcriber
        return { samples, urgent in try await transcriber.transcribe(Wav.encode(samples), urgent: urgent) }
    }
}
