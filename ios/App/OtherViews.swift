import HUCore
import SwiftUI
import UniformTypeIdentifiers

struct SettingsView: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        Form {
            Section {
                KeyField(name: "Groq", key: .groq)
                KeyField(name: "Cartesia", key: .cartesia)
                KeyField(name: "DeepSeek", key: .deepSeek)
                KeyField(name: "OpenRouter", key: .openRouter)
                if let problem = model.keyProblem { Text(problem).foregroundStyle(.red) }
            } header: {
                Text("API keys")
            } footer: {
                Text("Groq or Cartesia turns speech into text, so you need only one of them. DeepSeek writes the answers. OpenRouter is the backup for both. Keys are saved in this iPhone's Keychain.")
            }
            Section {
                Picker("Use first", selection: $model.speechFirst) {
                    Text("Groq").tag(SpeechService.groq)
                    Text("Cartesia").tag(SpeechService.cartesia)
                }
            } header: {
                Text("Speech to text")
            } footer: {
                Text("If the first one fails, the other is used when it has a key.")
            }
            Section("Answers") {
                Toggle("Add web search results", isOn: $model.webSearch)
                Picker("Skill", selection: $model.skill) {
                    Text("None").tag("")
                    ForEach(model.prompts.skills.keys.sorted(), id: \.self) { name in
                        Text(name.replacingOccurrences(of: "-", with: " ").capitalized).tag(name)
                    }
                }
            }
            Section {
                Text("Speech is sent to Groq, Cartesia or OpenRouter. Questions, your resume and photos are sent to DeepSeek or OpenRouter. Saved sessions stay on this iPhone.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Settings")
    }
}

private struct KeyField: View {
    @EnvironmentObject private var model: AppModel
    let name: String
    let key: KeyStore.Key
    @State private var text = ""

    var body: some View {
        SecureField("\(name) key", text: $text)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .onAppear { text = model.keys[key] ?? "" }
            .onChange(of: text) { if $0 != model.keys[key] { model.setKey(key, $0) } }
    }
}

struct DocumentEditor: View {
    let title: String
    @Binding var text: String
    @State private var importing = false
    @State private var problem: String?

    var body: some View {
        VStack {
            if let problem { Banner(text: problem) }
            TextEditor(text: $text).overlay(alignment: .topLeading) {
                if text.isEmpty { Text("Paste your text here").foregroundStyle(.secondary).padding(8).allowsHitTesting(false) }
            }
        }
        .padding(.horizontal)
        .navigationTitle(title)
        .toolbar {
            Button("Import") { importing = true }
            Button("Clear", role: .destructive) { text = "" }.disabled(text.isEmpty)
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.plainText, UTType(filenameExtension: "md") ?? .plainText]) { result in
            do {
                let url = try result.get()
                let opened = url.startAccessingSecurityScopedResource()
                defer { if opened { url.stopAccessingSecurityScopedResource() } }
                text = try String(contentsOf: url, encoding: .utf8)
                problem = nil
            } catch {
                problem = "Could not read that file. Use a .txt or .md file, or paste the text."
            }
        }
    }
}

struct BriefEditor: View {
    @Binding var brief: MeetingBrief

    var body: some View {
        Form {
            TextField("Your name", text: $brief.name)
            TextField("Your role", text: $brief.role)
            field("Meeting agenda", $brief.agenda)
            field("What you are working on, and progress", $brief.workStatus)
            field("Notes", $brief.notes)
        }
        .navigationTitle("Meeting details")
    }

    private func field(_ title: String, _ text: Binding<String>) -> some View {
        Section(title) { TextField(title, text: text, axis: .vertical).lineLimit(3...10) }
    }
}

struct SessionList: View {
    @EnvironmentObject private var model: AppModel

    var body: some View { SessionListContent(store: model.sessions) }
}

private struct SessionListContent: View {
    @ObservedObject var store: SessionStore

    var body: some View {
        List {
            if store.sessions.isEmpty { Text("No sessions yet").foregroundStyle(.secondary) }
            ForEach(store.sessions) { session in
                NavigationLink(session.title) { SessionDetail(session: session) }
            }
            .onDelete { rows in rows.map { store.sessions[$0].id }.forEach(store.delete) }
        }
        .navigationTitle("Saved sessions")
    }
}

private struct SessionDetail: View {
    @EnvironmentObject private var model: AppModel
    @State var session: SavedSession
    @State private var analyzing = false
    @State private var problem: String?

    var body: some View {
        List {
            if let problem { Banner(text: problem) }
            if let analysis = session.analysis { Section("Session analysis") { MarkdownText(analysis).textSelection(.enabled) } }
            ForEach(Array(session.entries.enumerated()), id: \.offset) { _, entry in
                VStack(alignment: .leading, spacing: 6) {
                    Text(title(entry)).font(.caption.bold()).foregroundStyle(.secondary)
                    if entry.kind == .answer { AnswerBlocks(answer: entry.text) } else { Text(entry.text).textSelection(.enabled) }
                }
            }
        }
        .navigationTitle(session.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if !session.isMeeting {
                Button(analyzing ? "Analyzing…" : "Analyze") { analyze() }.disabled(analyzing || session.entries.isEmpty)
            }
            ShareLink(item: TranscriptText.forExport(title: session.title, entries: session.entries, analysis: session.analysis))
        }
    }

    private func title(_ entry: TranscriptEntry) -> String {
        session.isMeeting && entry.kind == .question ? "HEARD" : entry.kind.label
    }

    private func analyze() {
        analyzing = true
        problem = nil
        let old = session.analysis
        Task {
            var text = ""
            do {
                for try await event in model.responder.analyze(session.entries) {
                    if case .delta(let more) = event {
                        text += more
                        session.analysis = text
                    }
                }
                model.sessions.save(session)
            } catch {
                session.analysis = old
                problem = error.localizedDescription
            }
            analyzing = false
        }
    }
}

/// A normal chat with pictures. Not saved.
struct ChatView: View {
    private struct Message: Identifiable {
        let id = UUID()
        var isUser: Bool
        var text: String
    }

    @EnvironmentObject private var model: AppModel
    @State private var messages: [Message] = []
    @State private var draft = ""
    @State private var problem: String?
    @State private var running: Task<Void, Never>?

    var body: some View {
        VStack {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 16) {
                        ForEach(messages) { message in
                            Group {
                                if message.isUser {
                                    Text(message.text).padding(10)
                                        .background(Color.accentColor.opacity(0.15), in: RoundedRectangle(cornerRadius: 12))
                                } else if message.text.isEmpty {
                                    ProgressView()
                                } else {
                                    MarkdownText(message.text).textSelection(.enabled)
                                }
                            }
                            .id(message.id)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .onChange(of: messages.count) { _ in
                    if let last = messages.last(where: \.isUser) { withAnimation { proxy.scrollTo(last.id, anchor: .top) } }
                }
            }
            if let problem { Banner(text: problem) }
            HStack {
                ImageButtons { send(image: $0) }.disabled(running != nil)
                TextField("Message", text: $draft, axis: .vertical).textFieldStyle(.roundedBorder).lineLimit(1...5)
                if let running {
                    Button("Stop") { running.cancel() }
                } else {
                    Button("Send") { send(image: nil) }.disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .padding(.horizontal)
        .padding(.bottom, 8)
        .navigationTitle("Chat")
        .navigationBarTitleDisplayMode(.inline)
        .onDisappear { running?.cancel() }
    }

    private func send(image: PickedImage?) {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        let history = messages.filter { !$0.text.isEmpty }.map { AssistMessage($0.isUser ? .user : .assistant, $0.text) }
        draft = ""
        problem = nil
        messages.append(Message(isUser: true, text: image == nil ? text : "📷 \(text.isEmpty ? "Photo" : text)"))
        let reply = Message(isUser: false, text: "")
        messages.append(reply)
        let stream = image.map {
            model.responder.image(base64: $0.base64, mime: $0.mime, userPrompt: text, fromCamera: $0.fromCamera, history: history)
        } ?? model.responder.chat(text, history: history)
        running = Task {
            do {
                for try await event in stream {
                    if case .delta(let more) = event, let i = messages.firstIndex(where: { $0.id == reply.id }) {
                        messages[i].text += more
                    }
                }
            } catch {
                if !Task.isCancelled { problem = error.localizedDescription }
            }
            messages.removeAll { $0.id == reply.id && $0.text.isEmpty }
            running = nil
        }
    }
}
