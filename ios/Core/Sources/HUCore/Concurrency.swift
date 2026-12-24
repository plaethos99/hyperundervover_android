import Foundation

public struct TimeoutError: LocalizedError, Sendable {
    public init() {}
    public var errorDescription: String? { "Timed out" }
}

/// Runs `operation`, or throws TimeoutError after `seconds`. The operation must respond to
/// cancellation, as URLSession does.
func withTimeout<T: Sendable>(_ seconds: Double, _ operation: @escaping @Sendable () async throws -> T) async throws -> T {
    try await withThrowingTaskGroup(of: T.self) { group in
        group.addTask { try await operation() }
        group.addTask {
            try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            throw TimeoutError()
        }
        defer { group.cancelAll() }
        guard let first = try await group.next() else { throw TimeoutError() }
        return first
    }
}

/// Resumes a continuation with whichever value arrives first.
private final class Once<T: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<T, Never>?

    init(_ continuation: CheckedContinuation<T, Never>) { self.continuation = continuation }

    func resume(_ value: T) {
        lock.lock()
        let waiting = continuation
        continuation = nil
        lock.unlock()
        waiting?.resume(returning: value)
    }
}

/// The task's value if it is ready within `seconds`, otherwise nil. The task keeps running.
func value<T: Sendable>(of task: Task<T, Never>, within seconds: Double) async -> T? {
    await withCheckedContinuation { (continuation: CheckedContinuation<T?, Never>) in
        let once = Once<T?>(continuation)
        let timer = Task {
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            once.resume(nil)
        }
        Task {
            once.resume(await task.value)
            timer.cancel()
        }
    }
}

/// Whichever task ends first, and whether that was the first one.
func firstOf<T: Sendable>(_ a: Task<T, Never>, _ b: Task<T, Never>) async -> (value: T, isFirst: Bool) {
    await withCheckedContinuation { (continuation: CheckedContinuation<(value: T, isFirst: Bool), Never>) in
        let once = Once<(value: T, isFirst: Bool)>(continuation)
        Task { once.resume((value: await a.value, isFirst: true)) }
        Task { once.resume((value: await b.value, isFirst: false)) }
    }
}

public func nowMillis() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
