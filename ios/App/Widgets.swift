import HUCore
import PhotosUI
import SwiftUI

/// An answer as blocks, like the desktop response window.
struct AnswerBlocks: View {
    let answer: String

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ForEach(Array(AnswerSections.split(answer).enumerated()), id: \.offset) { _, section in
                VStack(alignment: .leading, spacing: 4) {
                    if let title = section.title {
                        Text(title).font(.caption.bold()).foregroundStyle(Color.accentColor)
                    }
                    MarkdownText(section.body)
                }
            }
        }
        .textSelection(.enabled)
    }
}

/// Light markdown: bold and inline code, headings, bullets and code fences.
struct MarkdownText: View {
    private struct Line: Identifiable {
        var id: Int
        var text: String
        var isCode: Bool
    }

    private let lines: [Line]

    init(_ source: String) {
        var out: [Line] = []
        var inCode = false
        for (i, raw) in source.components(separatedBy: "\n").enumerated() {
            if raw.trimmingCharacters(in: .whitespaces).hasPrefix("```") {
                inCode.toggle()
            } else if inCode, let last = out.last, last.isCode {
                out[out.count - 1].text += "\n" + raw
            } else if inCode || !raw.trimmingCharacters(in: .whitespaces).isEmpty {
                out.append(Line(id: i, text: raw, isCode: inCode))
            }
        }
        lines = out
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(lines) { line in
                if line.isCode {
                    ScrollView(.horizontal) { Text(line.text).font(.callout.monospaced()).padding(8) }
                        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 8))
                } else {
                    styled(line.text)
                }
            }
        }
    }

    @ViewBuilder
    private func styled(_ raw: String) -> some View {
        let indent = CGFloat(raw.prefix { $0 == " " }.count)
        let text = raw.trimmingCharacters(in: .whitespaces)
        if text.hasPrefix("#") {
            inline(text.trimmingCharacters(in: CharacterSet(charactersIn: "# "))).font(.headline)
        } else if text.hasPrefix("- ") || text.hasPrefix("* ") || text.hasPrefix("• ") {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text("•")
                inline(String(text.dropFirst(2)))
            }
            .padding(.leading, indent * 4)
        } else if text.allSatisfy({ $0 == "-" }) {
            Divider()
        } else {
            inline(text)
        }
    }

    private func inline(_ text: String) -> Text {
        let options = AttributedString.MarkdownParsingOptions(interpretedSyntax: .inlineOnlyPreservingWhitespace)
        return Text((try? AttributedString(markdown: text, options: options)) ?? AttributedString(text))
    }
}

struct Banner: View {
    let text: String
    var color = Color.red

    var body: some View {
        Text(text).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
            .padding(10).background(color.opacity(0.15), in: RoundedRectangle(cornerRadius: 10))
    }
}

/// Shows that the app can hear.
struct SoundMeter: View {
    @ObservedObject var audio: AudioInput
    let detail: String

    var body: some View {
        HStack {
            Image(systemName: "mic.fill")
            ProgressView(value: Double(audio.level)).animation(.linear(duration: 0.1), value: audio.level)
            Text(detail).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
        }
    }
}

/// A picture ready to send.
struct PickedImage: Equatable {
    var base64: String
    var fromCamera: Bool
    let mime = "image/jpeg"

    /// At most 2048 pixels on the long side, like the Android app.
    init?(_ image: UIImage, fromCamera: Bool) {
        let longest = max(image.size.width * image.scale, image.size.height * image.scale)
        guard longest > 0 else { return nil }
        let ratio = min(1, 2048 / longest) * image.scale
        let size = CGSize(width: image.size.width * ratio, height: image.size.height * ratio)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let jpeg = UIGraphicsImageRenderer(size: size, format: format)
            .jpegData(withCompressionQuality: 0.9) { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
        base64 = jpeg.base64EncodedString()
        self.fromCamera = fromCamera
    }
}

/// Camera and photo buttons that hand over a picture.
struct ImageButtons: View {
    let onPick: (PickedImage) -> Void
    @State private var item: PhotosPickerItem?
    @State private var showCamera = false

    var body: some View {
        HStack(spacing: 14) {
            if UIImagePickerController.isSourceTypeAvailable(.camera) {
                Button { showCamera = true } label: { Image(systemName: "camera") }
                    .accessibilityLabel("Take a photo")
            }
            PhotosPicker(selection: $item, matching: .images) { Image(systemName: "photo") }
                .accessibilityLabel("Choose a photo or screenshot")
        }
        .buttonStyle(.borderless)
        .font(.title3)
        .onChange(of: item) { picked in
            guard let picked else { return }
            item = nil
            Task {
                if let data = try? await picked.loadTransferable(type: Data.self), let image = UIImage(data: data),
                   let ready = PickedImage(image, fromCamera: false) {
                    onPick(ready)
                }
            }
        }
        .fullScreenCover(isPresented: $showCamera) {
            CameraView { image in
                showCamera = false
                if let image, let ready = PickedImage(image, fromCamera: true) { onPick(ready) }
            }
            .ignoresSafeArea()
        }
    }
}

private struct CameraView: UIViewControllerRepresentable {
    let done: (UIImage?) -> Void

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let controller = UIImagePickerController()
        controller.sourceType = .camera
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ controller: UIImagePickerController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(done: done) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let done: (UIImage?) -> Void
        init(done: @escaping (UIImage?) -> Void) { self.done = done }

        func imagePickerController(_ picker: UIImagePickerController,
                                   didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            done(info[.originalImage] as? UIImage)
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { done(nil) }
    }
}
