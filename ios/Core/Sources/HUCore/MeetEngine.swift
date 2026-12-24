import Combine
import Foundation

/// Meet mode: a running transcript, and an Answer button that gives a short reply to say out loud.
@MainActor
public final class MeetEngine: ObservableObject {
    public struct Reply: Identifiable, Equatable, Sendable {
        public var id: Int
        /// Milliseconds from the start of the meeting
        public var atMillis: Int64
        public var text = ""
        public var isStreaming = true
        public var modelLabel: String?
        public var error: String?
    }

    @Published public private(set) var segments: [MeetSegment] = []
    @Published public private(set) var replies: [Reply] = []
    @Published public private(set) var pendingUtterances = 0
    @Published public var muted = false
    @Published public var notice: String?

    public let startMillis: Int64
    private let brief: MeetingBrief
    private let transcribe: InterviewEngine.Transcribe
    private let respond: (MeetPrompt) -> EventStream
    private let flushAudio: () async -> [Float]?
    private let record: (TranscriptEntry) -> Void
    private var lastSegment: Task<Void, Never>?
    private var nextId = 1

    public var isAnswering: Bool { replies.last?.isStreaming ?? false }

    public init(brief: MeetingBrief, transcribe: @escaping InterviewEngine.Transcribe,
                respond: @escaping (MeetPrompt) -> EventStream, flushAudio: @escaping () async -> [Float]?,
                record: @escaping (TranscriptEntry) -> Void, startMillis: Int64 = nowMillis()) {
        self.brief = brief
        self.transcribe = transcribe
        self.respond = respond
        self.flushAudio = flushAudio
        self.record = record
        self.startMillis = startMillis
    }

    public func onUtterance(_ samples: [Float]) {
        if !muted { add(samples, urgent: false) }
    }

    /// Transcribes in parallel, but adds lines in the order they were spoken.
    private func add(_ samples: [Float], urgent: Bool) {
        let at = nowMillis()
        let previous = lastSegment
        let transcribe = self.transcribe
        pendingUtterances += 1
        let text = Task { () -> Result<String, Error> in
            do { return .success(try await transcribe(samples, urgent)) } catch { return .failure(error) }
        }
        lastSegment = Task {
            await previous?.value
            switch await text.value {
            case .success(let line):
                if !JunkFilter.isJunk(line) {
                    segments.append(MeetSegment(text: line.trimmed, atMillis: at))
                    record(TranscriptEntry(kind: .question, text: line.trimmed, atMillis: at))
                }
            case .failure(let error):
                notice = "Transcription failed: \(error.localizedDescription)"
            }
            pendingUtterances -= 1
        }
    }

    public func answer(guidance: String = "") async {
        if isAnswering { return }
        notice = nil
        let id = nextId
        nextId += 1
        let previous = replies.map { MeetReply(text: $0.text, atMillis: $0.atMillis, failed: $0.error != nil) }
        replies.append(Reply(id: id, atMillis: nowMillis() - startMillis))
        if let samples = await flushAudio() { add(samples, urgent: true) }
        await lastSegment?.value
        if segments.isEmpty {
            replies.removeAll { $0.id == id }
            if notice == nil { notice = "Nothing heard yet - still listening." }
            return
        }
        let prompt = MeetPromptBuilder.build(brief: brief, meetingName: nil, segments: segments,
                                             startMillis: startMillis, previous: previous, guidance: guidance)
        var failure: String?
        do {
            for try await event in respond(prompt) {
                switch event {
                case .source(let label): update(id) { $0.modelLabel = label }
                case .delta(let text): update(id) { $0.text += text }
                }
            }
        } catch {
            failure = error.localizedDescription
        }
        update(id) {
            $0.isStreaming = false
            $0.error = failure
        }
        if let text = replies.first(where: { $0.id == id })?.text, !text.isBlank {
            record(TranscriptEntry(kind: .answer, text: text, atMillis: nowMillis()))
        }
    }

    /// Transcribes what is still in the voice detector, waiting at most 10 seconds.
    public func end() async {
        if let samples = await flushAudio(), !muted { add(samples, urgent: false) }
        if let last = lastSegment { _ = await value(of: last, within: InterviewEngine.endWait) }
    }

    private func update(_ id: Int, _ change: (inout Reply) -> Void) {
        guard let index = replies.firstIndex(where: { $0.id == id }) else { return }
        change(&replies[index])
    }
}
