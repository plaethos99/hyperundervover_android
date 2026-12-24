import Foundation

/// A failed transcription request. `retryable` is false for errors that will not go away by
/// themselves (bad key, bad request).
public struct SttError: LocalizedError, Sendable {
    public var message: String
    public var retryable: Bool
    public var retryAfterSeconds: Double?

    public init(_ message: String, retryable: Bool, retryAfterSeconds: Double? = nil) {
        self.message = message
        self.retryable = retryable
        self.retryAfterSeconds = retryAfterSeconds
    }

    public var errorDescription: String? { message }
}

/// Sends one WAV clip and returns its text.
public typealias SttBackend = @Sendable (Data) async throws -> String

/// One backend that tries each in turn, or nil when there are none. All but the last get
/// `eachTimeout` seconds. If none works, the first one's error is reported.
public func firstWorking(_ backends: [SttBackend], eachTimeout: Double = 8) -> SttBackend? {
    if backends.count < 2 { return backends.first }
    return { wav in
        var firstError: Error?
        for (index, backend) in backends.enumerated() {
            do {
                if index == backends.count - 1 { return try await backend(wav) }
                return try await withTimeout(eachTimeout) { try await backend(wav) }
            } catch {
                try Task.checkCancellation()
                firstError = firstError ?? error
            }
        }
        throw firstError ?? TimeoutError()
    }
}

/// The chosen service (Groq or Cartesia) first, the others as the backup, with the same rules as the Android app:
/// - no key for one of them: use the other
/// - 429, 5xx, network error or timeout: send the same audio to the backup right away
/// - 429: stay on the backup until retry-after ends
/// - 3 failures in a row: stay on the backup for 60 s
/// - urgent audio (Answer pressed): if the primary is slow, also ask the backup, first reply wins
///
/// A bad key or bad request is reported, not hidden behind the backup.
public actor FailoverTranscriber {
    private let primary: @Sendable () async -> SttBackend?
    private let backup: @Sendable () async -> SttBackend?
    private let clock: @Sendable () -> Int64
    private let primaryTimeout: Double
    private let hedgeAfter: Double
    private let soloTimeout: Double

    private var failures = 0
    private var skipPrimaryUntil: Int64 = 0

    static let failuresBeforeBreak = 3
    static let breakMillis: Int64 = 60_000

    public init(primary: @escaping @Sendable () async -> SttBackend?,
                backup: @escaping @Sendable () async -> SttBackend?,
                clock: @escaping @Sendable () -> Int64 = nowMillis,
                primaryTimeout: Double = 4, hedgeAfter: Double = 1.5, soloTimeout: Double = 30) {
        self.primary = primary
        self.backup = backup
        self.clock = clock
        self.primaryTimeout = primaryTimeout
        self.hedgeAfter = hedgeAfter
        self.soloTimeout = soloTimeout
    }

    public func transcribe(_ wav: Data, urgent: Bool = false) async throws -> String {
        let limit = soloTimeout
        switch (await primary(), await backup()) {
        case (nil, nil):
            throw SttError("No speech service is set up. Add a Groq or Cartesia key in Settings.", retryable: false)
        case (let main?, nil):
            return try await withTimeout(limit) { try await main(wav) }
        case (nil, let spare?):
            return try await withTimeout(limit) { try await spare(wav) }
        case (let main?, let spare?):
            if clock() < skipPrimaryUntil {
                return try await withTimeout(limit) { try await spare(wav) }
            }
            return urgent ? try await hedged(wav, main, spare) : try await sequential(wav, main, spare)
        }
    }

    private func sequential(_ wav: Data, _ main: @escaping SttBackend, _ spare: @escaping SttBackend) async throws -> String {
        let result = await Self.attempt(main, wav, timeout: primaryTimeout)
        if let text = try settle(result) { return text }
        return try await withTimeout(soloTimeout) { try await spare(wav) }
    }

    private func hedged(_ wav: Data, _ main: @escaping SttBackend, _ spare: @escaping SttBackend) async throws -> String {
        let limit = soloTimeout
        let fromMain = Task { await Self.attempt(main, wav, timeout: limit) }
        if let early = await value(of: fromMain, within: hedgeAfter) {
            if let text = try settle(early) { return text }
            return try await withTimeout(limit) { try await spare(wav) }
        }
        let fromSpare = Task { await Self.attempt(spare, wav, timeout: limit) }
        let first = await firstOf(fromMain, fromSpare)
        if first.isFirst {
            if let text = try settle(first.value) {
                fromSpare.cancel()
                return text
            }
            return try await fromSpare.value.get()
        }
        if case .success(let text) = first.value {
            fromMain.cancel()
            return text
        }
        return try await fromMain.value.get()
    }

    /// The primary's text, or nil when the backup should be asked. Throws for errors that a
    /// backup would only hide.
    private func settle(_ result: Result<String, Error>) throws -> String? {
        switch result {
        case .success(let text):
            failures = 0
            return text
        case .failure(let error):
            if error is CancellationError { throw error }
            if let stt = error as? SttError, !stt.retryable { throw stt }
            recordFailure(error)
            return nil
        }
    }

    private static func attempt(_ backend: @escaping SttBackend, _ wav: Data, timeout: Double) async -> Result<String, Error> {
        do {
            return .success(try await withTimeout(timeout) { try await backend(wav) })
        } catch {
            return .failure(error)
        }
    }

    private func recordFailure(_ error: Error) {
        failures += 1
        if let wait = (error as? SttError)?.retryAfterSeconds {
            skipPrimaryUntil = clock() + Int64(wait * 1000)
        } else if failures >= Self.failuresBeforeBreak {
            skipPrimaryUntil = clock() + Self.breakMillis
        }
        if failures >= Self.failuresBeforeBreak { failures = 0 }
    }
}
