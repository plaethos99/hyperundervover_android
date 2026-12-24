import AVFoundation
import HUCore
import UIKit

/// The iPhone's mic as finished utterances. iOS gives the mic to one app at a time and never
/// shares call audio, so when a call takes the mic this says so and starts again afterwards.
@MainActor
final class AudioInput: ObservableObject {
    /// 0 to 1, for the sound meter
    @Published private(set) var level: Float = 0
    /// Why nothing is being heard, if something is wrong
    @Published private(set) var problem: String?

    var onUtterance: (([Float]) -> Void)?

    private var engine = AVAudioEngine()
    private let pipeline = AudioPipeline()
    private var observers: [NSObjectProtocol] = []
    private var wanted = false

    func start() async {
        wanted = true
        let allowed = await withCheckedContinuation { continuation in
            AVAudioSession.sharedInstance().requestRecordPermission { continuation.resume(returning: $0) }
        }
        guard wanted else { return }
        guard allowed else {
            problem = "Microphone is off for this app. Turn it on in iPhone Settings > HyperUndercover."
            return
        }
        pipeline.onUtterance = { [weak self] samples in Task { @MainActor in self?.onUtterance?(samples) } }
        pipeline.onLevel = { [weak self] level in Task { @MainActor in self?.level = level } }
        observe()
        run()
    }

    func stop() {
        wanted = false
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        level = 0
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    /// Closes the utterance in progress and returns it.
    func flush() async -> [Float]? { await pipeline.flush() }

    private func run() {
        guard wanted else { return }
        do {
            let session = AVAudioSession.sharedInstance()
            // Mixing lets other apps keep playing sound while this one listens.
            try session.setCategory(.playAndRecord, mode: .default, options: [.mixWithOthers, .defaultToSpeaker, .allowBluetooth])
            try session.setActive(true)
            engine.inputNode.removeTap(onBus: 0)
            engine.stop()
            engine = AVAudioEngine()
            let input = engine.inputNode
            let format = input.outputFormat(forBus: 0)
            guard format.sampleRate > 0, format.channelCount > 0, pipeline.prepare(format) else {
                problem = "Another app is using the mic."
                return
            }
            let pipeline = self.pipeline
            input.installTap(onBus: 0, bufferSize: 4096, format: format) { buffer, _ in pipeline.accept(buffer) }
            engine.prepare()
            try engine.start()
            problem = nil
        } catch {
            problem = "The mic could not start: \(error.localizedDescription)"
        }
    }

    private func observe() {
        guard observers.isEmpty else { return }
        let center = NotificationCenter.default
        observers = [
            center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
                let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
                let began = raw == AVAudioSession.InterruptionType.began.rawValue
                Task { @MainActor in self?.interrupted(began) }
            },
            // Headphones plugged in or out: the engine stops and needs the new format.
            center.addObserver(forName: .AVAudioEngineConfigurationChange, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.configurationChanged() }
            },
            // iOS does not always say when an interruption ends, so coming back is a second chance.
            center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.retry() }
            }
        ]
    }

    private func interrupted(_ began: Bool) {
        if began {
            level = 0
            problem = "A call or another app took the mic. iPhone does not let apps hear calls. Use another device for the call, on speaker."
        } else {
            run()
        }
    }

    private func configurationChanged() { if !engine.isRunning { run() } }

    private func retry() { if wanted && !engine.isRunning { run() } }
}

/// Turns mic buffers into 16 kHz frames of 100 ms, then into utterances. All work is on one queue.
private final class AudioPipeline: @unchecked Sendable {
    private static let frameSamples = 1600
    private let queue = DispatchQueue(label: "hyperundercover.audio")
    private let target = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16_000, channels: 1, interleaved: true)!
    private let segmenter = EnergySegmenter()
    private var converter: AVAudioConverter?
    private var pending: [Int16] = []

    var onUtterance: (@Sendable ([Float]) -> Void)?
    var onLevel: (@Sendable (Float) -> Void)?

    func prepare(_ format: AVAudioFormat) -> Bool {
        queue.sync {
            converter = AVAudioConverter(from: format, to: target)
            pending = []
            return converter != nil
        }
    }

    func accept(_ buffer: AVAudioPCMBuffer) {
        // The tap may reuse its buffer after returning, so finish with it here.
        queue.sync {
            guard let converter else { return }
            let capacity = AVAudioFrameCount(Double(buffer.frameLength) * 16_000 / buffer.format.sampleRate) + 64
            guard let out = AVAudioPCMBuffer(pcmFormat: target, frameCapacity: capacity) else { return }
            var given = false
            var error: NSError?
            converter.convert(to: out, error: &error) { _, status in
                if given {
                    status.pointee = .noDataNow
                    return nil
                }
                given = true
                status.pointee = .haveData
                return buffer
            }
            guard error == nil, let samples = out.int16ChannelData else { return }
            pending.append(contentsOf: UnsafeBufferPointer(start: samples[0], count: Int(out.frameLength)))
            while pending.count >= Self.frameSamples {
                let frame = Array(pending.prefix(Self.frameSamples))
                pending.removeFirst(Self.frameSamples)
                let peak = frame.reduce(0) { max($0, abs(Int($1))) }
                onLevel?(min(1, Float(peak) / 12_000))
                if let utterance = segmenter.accept(frame) { onUtterance?(utterance) }
            }
        }
    }

    func flush() async -> [Float]? {
        await withCheckedContinuation { continuation in
            queue.async { continuation.resume(returning: self.segmenter.flush()) }
        }
    }
}
