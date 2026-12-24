import Combine
import Foundation

/// Auto answers when the speaker stops. Manual waits for the Answer button.
public enum VoiceMode: String, Codable, Sendable { case auto, manual }

/// Question: what is heard is a question. Answer: it is your own spoken reply.
public enum InteractionMode: Sendable { case question, answer }

public struct InterviewTurn: Identifiable, Equatable, Sendable {
    public var id: Int
    public var question: String
    public var answer = ""
    public var isStreaming = true
    public var modelLabel: String?
    public var error: String?
    public var myAnswer: String?
    public var fromImage = false
}

/// The live interview flow, ported from the Android InterviewEngine (and so from the desktop's
/// AutoVoiceHelper and main.js). Audio, transcription, models and storage are passed in.
///
/// Speech arriving while an answer streams is not lost: it waits and is answered next.
@MainActor
public final class InterviewEngine: ObservableObject {
    public typealias Transcribe = @Sendable (_ samples: [Float], _ urgent: Bool) async throws -> String

    @Published public private(set) var turns: [InterviewTurn] = []
    @Published public private(set) var interaction = InteractionMode.question
    @Published public private(set) var pendingUtterances = 0
    @Published public private(set) var heardCount = 0
    @Published public var voiceMode: VoiceMode
    @Published public var muted = false
    @Published public var notice: String?

    public static let nothingCaptured = "No question captured - still listening."
    static let maxPending = 12
    static let historyMessages = 15
    static let endWait = 10.0

    private let transcribe: Transcribe
    private let answers: InterviewAnswers
    private let flushAudio: () async -> [Float]?
    private let record: (TranscriptEntry) -> Void
    private let sampleRate = 16_000

    private var pendingQuestions: [Task<String?, Never>] = []
    private var pendingReply: [Task<String?, Never>] = []
    private var lastAnswer: Task<Void, Never>?
    private var nextId = 1
    private var ended = false

    /// - Parameter flushAudio: Closes the utterance in progress and returns it, so a button press
    ///   mid-sentence keeps the words already spoken
    public init(voiceMode: VoiceMode, transcribe: @escaping Transcribe, answers: InterviewAnswers,
                flushAudio: @escaping () async -> [Float]?, record: @escaping (TranscriptEntry) -> Void) {
        self.voiceMode = voiceMode
        self.transcribe = transcribe
        self.answers = answers
        self.flushAudio = flushAudio
        self.record = record
    }

    /// A finished utterance from the voice detector.
    public func onUtterance(_ samples: [Float]) {
        if ended || muted { return }
        if interaction == .answer {
            pendingReply.append(transcription(samples, urgent: false))
            return
        }
        if samples.count < sampleRate * EnergySegmenter.minSpeechMillis / 1000 { return }
        heardCount += 1
        addQuestion(transcription(samples, urgent: false))
        if voiceMode == .auto { inTurn { await $0.answerPending(explicit: false) } }
    }

    /// The Answer button: answer what was heard, then record the user's own reply.
    public func tapAnswer() {
        if ended || interaction == .answer { return }
        interaction = .answer
        notice = nil
        inTurn { engine in
            if let samples = await engine.flushAudio() {
                engine.heardCount += 1
                engine.addQuestion(engine.transcription(samples, urgent: true))
            }
            await engine.answerPending(explicit: true)
        }
    }

    /// The Done button: store what the user said and listen for the next question.
    public func tapDone() {
        interaction = .question
        notice = nil
        Task { await collectReply() }
    }

    public func askTyped(_ text: String) {
        let question = text.trimmed
        if question.isEmpty || ended { return }
        inTurn { engine in
            await engine.runAnswer(question, fromImage: false, engine.answers.typed(question))
        }
    }

    public func askImage(base64: String, mime: String, userPrompt: String, fromCamera: Bool) {
        if ended { return }
        let label = userPrompt.isBlank ? "📷 Screenshot" : userPrompt.trimmed
        inTurn { engine in
            let stream = engine.answers.image(base64: base64, mime: mime, userPrompt: userPrompt,
                                              fromCamera: fromCamera, history: engine.history())
            await engine.runAnswer(label, fromImage: true, stream)
        }
    }

    /// Stops listening and finishes what is in flight, waiting at most 10 seconds.
    public func end() async {
        if ended { return }
        ended = true
        let work = Task {
            if interaction == .answer { await collectReply() }
            await lastAnswer?.value
        }
        _ = await value(of: work, within: Self.endWait)
    }

    // MARK: - Internals

    /// Answers run one at a time, in the order they were asked for.
    private func inTurn(_ work: @escaping @MainActor (InterviewEngine) async -> Void) {
        let previous = lastAnswer
        lastAnswer = Task {
            await previous?.value
            await work(self)
        }
    }

    private func transcription(_ samples: [Float], urgent: Bool) -> Task<String?, Never> {
        let transcribe = self.transcribe
        return Task {
            do {
                return try await transcribe(samples, urgent)
            } catch {
                notice = "Transcription failed: \(error.localizedDescription)"
                return nil
            }
        }
    }

    private func addQuestion(_ text: Task<String?, Never>) {
        pendingQuestions.append(text)
        if pendingQuestions.count > Self.maxPending { pendingQuestions.removeFirst() }
        pendingUtterances = pendingQuestions.count
    }

    private func join(_ parts: [Task<String?, Never>]) async -> String {
        var texts: [String] = []
        for part in parts {
            if let text = await part.value, !JunkFilter.isJunk(text) { texts.append(text.trimmed) }
        }
        return texts.joined(separator: " ")
    }

    /// Joins everything heard since the last answer, in order, and answers it.
    private func answerPending(explicit: Bool) async {
        let parts = pendingQuestions
        pendingQuestions = []
        pendingUtterances = 0
        let question = await join(parts)
        if question.isEmpty {
            // Say so: leaving the previous answer up reads as the old answer coming back.
            if explicit && voiceMode == .manual && notice == nil { notice = Self.nothingCaptured }
            return
        }
        await runAnswer(question, fromImage: false, answers.voice(question, history: history()))
    }

    private func runAnswer(_ question: String, fromImage: Bool, _ stream: EventStream) async {
        let id = nextId
        nextId += 1
        turns.append(InterviewTurn(id: id, question: question, fromImage: fromImage))
        notice = nil
        record(TranscriptEntry(kind: .question, text: question, atMillis: nowMillis(), fromImage: fromImage))
        var failure: String?
        do {
            for try await event in stream {
                switch event {
                case .source(let label): update(id) { $0.modelLabel = label }
                case .delta(let text): update(id) { $0.answer += text }
                }
            }
        } catch {
            // Hidden errors look like a flicker, so the reason stays on screen.
            failure = error.localizedDescription
        }
        update(id) {
            $0.isStreaming = false
            $0.error = failure
        }
        if let answer = turns.first(where: { $0.id == id })?.answer, !answer.isBlank {
            record(TranscriptEntry(kind: .answer, text: answer, atMillis: nowMillis()))
        }
    }

    /// Takes the reply segments, including what is still in the voice detector, and stores them.
    private func collectReply() async {
        if let samples = await flushAudio() { pendingReply.append(transcription(samples, urgent: false)) }
        let parts = pendingReply
        pendingReply = []
        let text = await join(parts)
        if text.isEmpty { return }
        record(TranscriptEntry(kind: .myAnswer, text: text, atMillis: nowMillis()))
        if let last = turns.last {
            update(last.id) { $0.myAnswer = [$0.myAnswer, text].compactMap { $0 }.joined(separator: " ") }
        }
    }

    private func update(_ id: Int, _ change: (inout InterviewTurn) -> Void) {
        guard let index = turns.firstIndex(where: { $0.id == id }) else { return }
        change(&turns[index])
    }

    /// The last few messages, so follow-up questions have context.
    private func history() -> [AssistMessage] {
        Array(turns.filter { !$0.isStreaming && !$0.answer.isBlank }
            .flatMap { [AssistMessage(.user, $0.question), AssistMessage(.assistant, $0.answer)] }
            .suffix(Self.historyMessages))
    }
}
