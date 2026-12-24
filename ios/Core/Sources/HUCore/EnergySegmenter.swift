import Foundation

/// The desktop app's voice detection (AutoVoiceHelper.js). A frame is silent when its peak is
/// under 150, checking every 10th sample. 800 ms of silence ends an utterance; anything under
/// 560 ms is dropped. Not thread-safe; drive it from one queue.
public final class EnergySegmenter {
    public static let silencePeak = 150
    public static let endSilenceMillis = 800
    public static let minSpeechMillis = 560
    public static let minFlushMillis = 400
    public static let maxMillis = 30_000

    private let sampleRate: Int
    private var buffer: [Int16] = []
    private var silentSamples = 0
    private var hadSpeech = false

    public init(sampleRate: Int = 16_000) {
        self.sampleRate = sampleRate
    }

    /// Feeds one frame. Returns a finished utterance when this frame ended one.
    public func accept(_ frame: [Int16]) -> [Float]? {
        if Self.isSilent(frame) {
            silentSamples += frame.count
            if hadSpeech { buffer.append(contentsOf: frame) }
        } else {
            hadSpeech = true
            silentSamples = 0
            buffer.append(contentsOf: frame)
        }
        if buffer.count >= samples(Self.maxMillis) { return close() }
        if hadSpeech && silentSamples >= samples(Self.endSilenceMillis) {
            if buffer.count >= samples(Self.minSpeechMillis) { return close() }
            reset()
        }
        return nil
    }

    /// Closes the utterance in progress (Answer or Done pressed mid-sentence).
    public func flush() -> [Float]? {
        if hadSpeech && buffer.count >= samples(Self.minFlushMillis) { return close() }
        reset()
        return nil
    }

    private func close() -> [Float] {
        let out = buffer.map { Float($0) / 32768 }
        reset()
        return out
    }

    private func reset() {
        buffer.removeAll(keepingCapacity: true)
        silentSamples = 0
        hadSpeech = false
    }

    private func samples(_ millis: Int) -> Int { sampleRate * millis / 1000 }

    public static func isSilent(_ frame: [Int16]) -> Bool {
        var peak = 0
        var i = 0
        while i < frame.count {
            let value = abs(Int(frame[i]))
            if value > peak { peak = value }
            i += 10
        }
        return peak < silencePeak
    }
}

/// 16-bit mono WAV, the format the speech services take.
public enum Wav {
    public static func encode(_ samples: [Float], sampleRate: Int = 16_000) -> Data {
        var data = Data(capacity: 44 + samples.count * 2)
        func put32(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { data.append(contentsOf: $0) } }
        func put16(_ v: UInt16) { withUnsafeBytes(of: v.littleEndian) { data.append(contentsOf: $0) } }
        let byteCount = UInt32(samples.count * 2)
        data.append(contentsOf: Array("RIFF".utf8))
        put32(36 + byteCount)
        data.append(contentsOf: Array("WAVE".utf8))
        data.append(contentsOf: Array("fmt ".utf8))
        put32(16)
        put16(1)                          // PCM
        put16(1)                          // mono
        put32(UInt32(sampleRate))
        put32(UInt32(sampleRate * 2))     // byte rate
        put16(2)                          // block align
        put16(16)                         // bits per sample
        data.append(contentsOf: Array("data".utf8))
        put32(byteCount)
        for s in samples {
            let clamped = max(-1, min(1, s))
            put16(UInt16(bitPattern: Int16(clamped * 32767)))
        }
        return data
    }
}
