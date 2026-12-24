import HUCore
import SwiftUI

@main
struct HyperUndercoverApp: App {
    @StateObject private var model = AppModel()

    var body: some Scene {
        WindowGroup {
            HomeView().environmentObject(model)
        }
    }
}

struct HomeView: View {
    @EnvironmentObject private var model: AppModel
    @State private var live: LiveMode?

    enum LiveMode: String, Identifiable {
        case interview, meet
        var id: String { rawValue }
    }

    var body: some View {
        NavigationStack {
            List {
                if let problem = model.setupProblem {
                    Section {
                        NavigationLink { SettingsView() } label: {
                            Label(problem, systemImage: "key.fill").foregroundStyle(.orange)
                        }
                    }
                }
                Section {
                    row("Interview mode", "Hears the question and shows a full answer", "person.wave.2.fill") { live = .interview }
                    row("Meet mode", "Live transcript and a short reply to say", "video.fill") { live = .meet }
                } footer: {
                    Text("An iPhone does not let any app hear phone calls or other apps. Run the call on another device, on speaker, next to this phone.")
                }
                Section("Your details") {
                    NavigationLink("Resume") { DocumentEditor(title: "Resume", text: $model.resume) }
                    NavigationLink("Job description") { DocumentEditor(title: "Job description", text: $model.jobDescription) }
                    NavigationLink("Custom prompt") { DocumentEditor(title: "Custom prompt", text: $model.customPrompt) }
                    NavigationLink("Meeting details") { BriefEditor(brief: $model.brief) }
                }
                Section {
                    NavigationLink("Chat") { ChatView() }
                    NavigationLink("Saved sessions") { SessionList() }
                    NavigationLink("Settings") { SettingsView() }
                }
            }
            .navigationTitle("HyperUndercover")
            .fullScreenCover(item: $live) { mode in
                switch mode {
                case .interview: InterviewView(model: model)
                case .meet: MeetView(model: model)
                }
            }
            .alert("Could not load the prompts", isPresented: .constant(model.promptError != nil)) {} message: {
                Text(model.promptError ?? "")
            }
        }
    }

    private func row(_ title: String, _ detail: String, _ icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label {
                VStack(alignment: .leading) {
                    Text(title).font(.headline).foregroundStyle(Color.primary)
                    Text(detail).font(.subheadline).foregroundStyle(.secondary)
                }
            } icon: {
                Image(systemName: icon)
            }
        }
    }
}
