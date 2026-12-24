import HUCore
import SwiftUI

/// Collects a session's entries and saves after each one, so a crash loses nothing.
@MainActor
final class SessionRecorder {
    private(set) var session: SavedSession
    private let store: SessionStore

    init(store: SessionStore, isMeeting: Bool) {
        self.store = store
        let now = Date()
        let kind = isMeeting ? "Meeting" : "Interview"
        session = SavedSession(title: "\(kind) \(now.formatted(date: .abbreviated, time: .shortened))",
                               startedAt: now, isMeeting: isMeeting)
    }

    func add(_ entry: TranscriptEntry) {
        session.entries.append(entry)
        store.save(session)
    }
}

struct InterviewView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var model: AppModel
    @StateObject private var audio: AudioInput
    @StateObject private var engine: InterviewEngine
    @State private var typed = ""
    @State private var ending = false

    init(model: AppModel) {
        self.model = model
        let audio = AudioInput()
        let recorder = SessionRecorder(store: model.sessions, isMeeting: false)
        let engine = InterviewEngine(voiceMode: model.voiceMode, transcribe: model.transcribe, answers: model.responder,
                                     flushAudio: { await audio.flush() }, record: { recorder.add($0) })
        audio.onUtterance = { [weak engine] in engine?.onUtterance($0) }
        _audio = StateObject(wrappedValue: audio)
        _engine = StateObject(wrappedValue: engine)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 10) {
                SoundMeter(audio: audio, detail: "Heard \(engine.heardCount)")
                Picker("When to answer", selection: $engine.voiceMode) {
                    Text("Auto").tag(VoiceMode.auto)
                    Text("Tap to answer").tag(VoiceMode.manual)
                }
                .pickerStyle(.segmented)
                .onChange(of: engine.voiceMode) { model.voiceMode = $0 }
                if let problem = audio.problem { Banner(text: problem) }
                if let notice = engine.notice { Banner(text: notice, color: .orange) }
                turns
                controls
            }
            .padding(.horizontal)
            .navigationTitle("Interview")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { engine.muted.toggle() } label: { Image(systemName: engine.muted ? "mic.slash.fill" : "mic") }
                        .accessibilityLabel(engine.muted ? "Listen again" : "Pause listening")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(ending ? "Saving…" : "End") { end() }.disabled(ending)
                }
            }
        }
        .task { await audio.start() }
        .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
    }

    private var turns: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 20) {
                    if engine.turns.isEmpty {
                        Text(engine.voiceMode == .auto ? "Listening. The answer appears when the question ends."
                             : "Listening. Tap Answer when the question ends.").foregroundStyle(.secondary)
                    }
                    ForEach(engine.turns) { turn in
                        VStack(alignment: .leading, spacing: 8) {
                            Text(turn.question).font(.headline)
                            if turn.answer.isEmpty && turn.isStreaming { ProgressView() } else { AnswerBlocks(answer: turn.answer) }
                            if let error = turn.error { Banner(text: error) }
                            if let mine = turn.myAnswer { Text("You said: \(mine)").font(.callout).foregroundStyle(.secondary) }
                            if let label = turn.modelLabel { Text(label).font(.caption2).foregroundStyle(.secondary) }
                        }
                        .id(turn.id)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .onChange(of: engine.turns.last?.id) { id in
                // The start of the new answer, so reading is never pushed off the screen
                if let id { withAnimation { proxy.scrollTo(id, anchor: .top) } }
            }
        }
    }

    private var controls: some View {
        VStack(spacing: 10) {
            HStack {
                ImageButtons { image in
                    engine.askImage(base64: image.base64, mime: image.mime, userPrompt: typed, fromCamera: image.fromCamera)
                    typed = ""
                }
                TextField("Type a question", text: $typed, axis: .vertical).textFieldStyle(.roundedBorder).lineLimit(1...4)
                Button("Send") {
                    engine.askTyped(typed)
                    typed = ""
                }
                .disabled(typed.isEmpty)
            }
            Button {
                if engine.interaction == .question { engine.tapAnswer() } else { engine.tapDone() }
            } label: {
                Text(engine.interaction == .question ? "ANSWER" : "DONE - recording your reply")
                    .font(.headline).frame(maxWidth: .infinity).padding(.vertical, 8)
            }
            .buttonStyle(.borderedProminent)
            .tint(engine.interaction == .question ? .accentColor : .green)
        }
        .padding(.bottom, 8)
    }

    private func end() {
        ending = true
        Task {
            await engine.end()
            audio.stop()
            dismiss()
        }
    }
}

struct MeetView: View {
    @Environment(\.dismiss) private var dismiss
    @StateObject private var audio: AudioInput
    @StateObject private var engine: MeetEngine
    @State private var guidance = ""
    @State private var ending = false

    init(model: AppModel) {
        let audio = AudioInput()
        let recorder = SessionRecorder(store: model.sessions, isMeeting: true)
        let responder = model.responder
        let engine = MeetEngine(brief: model.brief, transcribe: model.transcribe, respond: { responder.meet($0) },
                                flushAudio: { await audio.flush() }, record: { recorder.add($0) })
        audio.onUtterance = { [weak engine] in engine?.onUtterance($0) }
        _audio = StateObject(wrappedValue: audio)
        _engine = StateObject(wrappedValue: engine)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 10) {
                SoundMeter(audio: audio, detail: "Lines \(engine.segments.count)")
                if let problem = audio.problem { Banner(text: problem) }
                if let notice = engine.notice { Banner(text: notice, color: .orange) }
                if let reply = engine.replies.last {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 8) {
                            if reply.text.isEmpty && reply.isStreaming { ProgressView() } else { MarkdownText(reply.text).font(.title3) }
                            if let error = reply.error { Banner(text: error) }
                            if let label = reply.modelLabel { Text(label).font(.caption2).foregroundStyle(.secondary) }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding()
                    }
                    .background(Color.accentColor.opacity(0.1), in: RoundedRectangle(cornerRadius: 12))
                }
                transcript
                HStack {
                    TextField("Hint for the reply (optional)", text: $guidance).textFieldStyle(.roundedBorder)
                    Button("Answer") {
                        let hint = guidance
                        guidance = ""
                        Task { await engine.answer(guidance: hint) }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(engine.isAnswering)
                }
                .padding(.bottom, 8)
            }
            .padding(.horizontal)
            .navigationTitle("Meet")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { engine.muted.toggle() } label: { Image(systemName: engine.muted ? "mic.slash.fill" : "mic") }
                        .accessibilityLabel(engine.muted ? "Listen again" : "Pause listening")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(ending ? "Saving…" : "End") {
                        ending = true
                        Task {
                            await engine.end()
                            audio.stop()
                            dismiss()
                        }
                    }
                    .disabled(ending)
                }
            }
        }
        .task { await audio.start() }
        .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
    }

    private var transcript: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 6) {
                    ForEach(Array(engine.segments.enumerated()), id: \.offset) { index, line in
                        Text("\(MeetPromptBuilder.formatTime(line.atMillis - engine.startMillis))  \(line.text)").id(index)
                    }
                    if engine.segments.isEmpty { Text("Listening…").foregroundStyle(.secondary) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .onChange(of: engine.segments.count) { count in withAnimation { proxy.scrollTo(count - 1, anchor: .bottom) } }
        }
    }
}
