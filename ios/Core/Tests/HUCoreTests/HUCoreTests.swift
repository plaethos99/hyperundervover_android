import XCTest
@testable import HUCore

private let prompts = DesktopPrompts(system: "SYSTEM", vision: "VISION", searchDecision: "DECIDE", webNotes: "NOTES",
                                     sessionAnalysis: "ANALYZE", resumeBlock: "RESUME<{{RESUME}}>")

/// Replies per model name, and remembers every request body.
private final class FakeChat: ChatClient, @unchecked Sendable {
    enum Script { case text([String]), fail(String), failAfter([String]), silent }
    private let lock = NSLock()
    private var bodies: [[String: Any]] = []
    let scripts: [String: Script]

    init(_ scripts: [String: Script]) { self.scripts = scripts }

    var requests: [[String: Any]] { lock.lock(); defer { lock.unlock() }; return bodies }

    func stream(provider: CloudProvider, apiKey: String, body: ChatBody) -> AsyncThrowingStream<String, Error> {
        let json = jsonObject(body.json) ?? [:]
        lock.lock(); bodies.append(json); lock.unlock()
        let script = scripts[json["model"] as? String ?? ""] ?? .fail("no script")
        return AsyncThrowingStream { c in
            switch script {
            case .text(let parts): parts.forEach { c.yield($0) }; c.finish()
            case .fail(let why): c.finish(throwing: HttpError(message: why))
            case .failAfter(let parts): parts.forEach { c.yield($0) }; c.finish(throwing: HttpError(message: "cut"))
            case .silent: break
            }
        }
    }
}

private let keys = AssistSettings(deepSeekKey: "d", openRouterKey: "o")

private func responder(_ chat: FakeChat, _ context: AssistContext = AssistContext(),
                       search: [WebResult] = []) -> AssistResponder {
    AssistResponder(chat: chat, search: { _, _, _ in search }, prompts: prompts,
                    settings: { keys }, context: { context })
}

private func text(_ stream: EventStream) async throws -> String {
    var out = ""
    for try await event in stream { if case .delta(let t) = event { out += t } }
    return out
}

final class PromptTests: XCTestCase {
    func testResumeGoesOnTheEnd() {
        XCTAssertEqual(AssistPrompts.interviewSystem(prompts, AssistContext(resume: " me ")), "SYSTEM\n\nRESUME<me>")
        XCTAssertEqual(AssistPrompts.interviewSystem(prompts, AssistContext(customPrompt: "MINE")), "MINE")
        XCTAssertNil(AssistPrompts.plainSystem(prompts, AssistContext()))
    }

    func testJobDescriptionDropsThirtyYearsWithResume() {
        let jd = AssistContext(jobDescription: "JD")
        XCTAssertTrue(AssistPrompts.withJobDescription("Q", jd).contains("30 years"))
        let both = AssistContext(resume: "R", jobDescription: "JD")
        XCTAssertFalse(AssistPrompts.withJobDescription("Q", both).contains("30 years"))
        XCTAssertEqual(AssistPrompts.withJobDescription("Q", AssistContext()), "Q")
    }

    func testJunk() {
        for junk in [nil, "", "ok", "Thank you.", " ... ", "?!?!"] { XCTAssertTrue(JunkFilter.isJunk(junk)) }
        XCTAssertFalse(JunkFilter.isJunk("What is Kubernetes?"))
    }

    func testAnswerSplitsIntoDesktopSections() {
        let parts = AnswerSections.split("SHORT ANSWER\nHi\n\n**🔍 DETAILED ANALYSIS**\n- a\n✅ CLOSING REMARKS\nBye\n\n---\n\nweb")
        XCTAssertEqual(parts.map(\.title), ["SHORT ANSWER", "🔍 DETAILED ANALYSIS", "✅ CLOSING REMARKS", nil])
        XCTAssertEqual(parts.map(\.body), ["Hi", "- a", "Bye", "web"])
    }

    /// The real files that ship in the app.
    func testDesktopPromptFilesLoad() throws {
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<5 { root.deleteLastPathComponent() }
        let real = try DesktopPrompts.load(from: root.appendingPathComponent("app/src/main/assets/desktop"))
        XCTAssertTrue(real.resumeBlock.contains(AssistPrompts.resumeMark))
        XCTAssertTrue(real.system.contains("SHORT ANSWER"))
        XCTAssertEqual(real.skills.count, 15)
    }

    func testMeetPrompt() {
        let prompt = MeetPromptBuilder.build(
            brief: MeetingBrief(name: "Sam"), meetingName: nil,
            segments: [MeetSegment(text: "Any update?", atMillis: 66_000)], startMillis: 1_000,
            previous: [MeetReply(text: "bad", atMillis: 0, failed: true)])
        XCTAssertTrue(prompt.user.hasPrefix(prompt.stablePrefix))
        XCTAssertTrue(prompt.user.contains("[01:05] Any update?"))
        XCTAssertFalse(prompt.user.contains("bad"))
        XCTAssertTrue(prompt.system.contains("Name: Sam"))
    }
}

final class AudioTests: XCTestCase {
    private let loud = [Int16](repeating: 1000, count: 1600), quiet = [Int16](repeating: 0, count: 1600)

    func testUtteranceEndsAfterSilence() {
        let s = EnergySegmenter()
        for _ in 0..<6 { XCTAssertNil(s.accept(loud)) }
        for _ in 0..<7 { XCTAssertNil(s.accept(quiet)) }
        XCTAssertEqual(s.accept(quiet)?.count, 14 * 1600)
        XCTAssertNil(s.flush())
    }

    func testFlushNeeds400Millis() {
        let s = EnergySegmenter()
        for _ in 0..<3 { _ = s.accept(loud) }
        XCTAssertNil(s.flush())
        for _ in 0..<4 { _ = s.accept(loud) }
        XCTAssertEqual(s.flush()?.count, 6400)
    }

    func testWavHeader() {
        let wav = Wav.encode([0, 1, -1])
        XCTAssertEqual(wav.count, 50)
        XCTAssertEqual(String(data: wav.prefix(4), encoding: .ascii), "RIFF")
    }
}

final class ResponderTests: XCTestCase {
    func testVoiceRequestMatchesDesktop() async throws {
        let chat = FakeChat(["deepseek-flash": .text(["a", "b"])])
        let out = try await text(responder(chat, AssistContext(resume: "R")).voice("Q", history: []))
        XCTAssertEqual(out, "ab")
        let body = chat.requests[0]
        XCTAssertEqual(body["temperature"] as? Double, 0.5)
        XCTAssertEqual(body["max_tokens"] as? Int, 8000)
        XCTAssertEqual((body["thinking"] as? [String: String])?["type"], "disabled")
        let messages = body["messages"] as? [[String: String]]
        XCTAssertEqual(messages?[0]["content"], "SYSTEM\n\nRESUME<R>")
    }

    func testFallsBackToNextModel() async throws {
        let chat = FakeChat(["deepseek-flash": .fail("down"), "anthropic/claude-haiku-5.5": .text(["ok"])])
        let out = try await text(responder(chat).typed("Q"))
        XCTAssertEqual(out, "ok")
    }

    func testNoSplicingAfterTextWasShown() async {
        let chat = FakeChat(["deepseek-flash": .failAfter(["half"]), "anthropic/claude-haiku-5.5": .text(["other"])])
        do {
            _ = try await text(responder(chat).typed("Q"))
            XCTFail("expected an error")
        } catch {
            XCTAssertEqual((error as? ChainError)?.emittedAny, true)
        }
        XCTAssertEqual(chat.requests.count, 1)
    }

    func testSilentModelTimesOut() async throws {
        let chain = CloudChain(chat: FakeChat(["deepseek-flash": .silent, "anthropic/claude-haiku-5.5": .text(["ok"])]),
                               firstTokenTimeout: 0.1)
        let done = expectation(description: "fallback answered")
        try await chain.run(keys, emit: { if $0 == .delta("ok") { done.fulfill() } }) {
            .messages($0.provider, model: $0.model, messages: [], temperature: 0, maxTokens: 1)
        }
        await fulfillment(of: [done], timeout: 1)
    }

    func testWebNotesFilter() {
        let results = [WebResult(title: "Terraform 1.10", url: "https://www.hashicorp.com/x", siteName: "", date: nil, summary: "s", score: 2)]
        func keep(_ line: String) -> Bool {
            WebNotes.keep(line, scope: "What is new in terraform", answerWords: ["variables"], results: results)
        }
        XCTAssertTrue(keep("Ephemeral values arrived in 1.10 [1]"))
        XCTAssertFalse(keep("Ephemeral values arrived in 1.10"))
        XCTAssertFalse(keep("Azure terraform support improved [1]"))
        XCTAssertEqual(WebNotes.parseDecision("SEARCH: terraform news"), "terraform news")
        XCTAssertNil(WebNotes.parseDecision("NO"))
        XCTAssertTrue(WebNotes.formatSources("x [1]", results: results).contains("hashicorp.com"))
    }

    func testSseParsing() {
        XCTAssertEqual(SseChunk.parse("data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}")?.content, "hi")
        XCTAssertEqual(SseChunk.parse("data: [DONE]")?.done, true)
        XCTAssertNil(SseChunk.parse(": keep-alive"))
    }
}

final class FailoverTests: XCTestCase {
    private func make(_ main: @escaping SttBackend, _ spare: @escaping SttBackend) -> FailoverTranscriber {
        FailoverTranscriber(primary: { main }, backup: { spare }, primaryTimeout: 0.3, hedgeAfter: 0.1, soloTimeout: 2)
    }

    func testBackupTakesOver() async throws {
        let t = make({ _ in throw SttError("busy", retryable: true, retryAfterSeconds: 60) }, { _ in "spare" })
        let out = try await t.transcribe(Data())
        XCTAssertEqual(out, "spare")
    }

    func testBadKeyIsReported() async {
        let t = make({ _ in throw SttError("bad key", retryable: false) }, { _ in "spare" })
        do {
            _ = try await t.transcribe(Data())
            XCTFail("expected an error")
        } catch {
            XCTAssertEqual(error.localizedDescription, "bad key")
        }
    }

    func testBackupsAreTriedInTurn() async throws {
        let down: SttBackend = { _ in throw SttError("cartesia down", retryable: true) }
        let slow: SttBackend = { _ in try await Task.sleep(nanoseconds: 5_000_000_000); return "slow" }
        let out = try await firstWorking([down, slow, { _ in "router" }], eachTimeout: 0.1)?(Data())
        XCTAssertEqual(out, "router")
        do {
            _ = try await firstWorking([down, { _ in throw SttError("other", retryable: true) }])?(Data())
            XCTFail("expected an error")
        } catch {
            XCTAssertEqual(error.localizedDescription, "cartesia down")
        }
        XCTAssertNil(firstWorking([]))
    }

    func testChosenServiceComesFirstAndNeedsAKey() {
        XCTAssertEqual(AssistSettings(openRouterKey: "o", groqKey: "g", cartesiaKey: "c").speechOrder, [.groq, .cartesia, .openRouter])
        XCTAssertEqual(AssistSettings(groqKey: "g", cartesiaKey: "c", speechFirst: .cartesia).speechOrder, [.cartesia, .groq])
        XCTAssertEqual(AssistSettings(groqKey: "g", speechFirst: .cartesia).speechOrder, [.groq])
    }

    func testUploadFormHasTheAudioAndFields() {
        let request = CloudServices.form("https://api.cartesia.ai/stt", Data("WAVDATA".utf8), key: " k ", fields: [("model", "ink-whisper")])
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer k")
        let body = String(data: request.httpBody ?? Data(), encoding: .utf8) ?? ""
        XCTAssertTrue(body.contains("WAVDATA") && body.contains("name=\"model\"\r\n\r\nink-whisper\r\n"))
    }

    func testUrgentAudioAsksBoth() async throws {
        let t = make({ _ in try await Task.sleep(nanoseconds: 1_500_000_000); return "main" }, { _ in "spare" })
        let out = try await t.transcribe(Data(), urgent: true)
        XCTAssertEqual(out, "spare")
    }
}

@MainActor
final class EngineTests: XCTestCase {
    private struct Echo: InterviewAnswers {
        func voice(_ q: String, history: [AssistMessage]) -> EventStream { reply("\(history.count):\(q)") }
        func typed(_ q: String) -> EventStream { reply(q) }
        func image(base64: String, mime: String, userPrompt: String, fromCamera: Bool, history: [AssistMessage]) -> EventStream { reply("img") }
        private func reply(_ text: String) -> EventStream {
            EventStream { $0.yield(.source("m")); $0.yield(.delta(text)); $0.finish() }
        }
    }

    private let second = [Float](repeating: 0.1, count: 16_000)

    private final class Log { var entries: [TranscriptEntry] = [] }

    private func engine(_ mode: VoiceMode, _ log: Log, flush: [Float]? = nil) -> InterviewEngine {
        InterviewEngine(voiceMode: mode, transcribe: { samples, urgent in urgent ? "urgent words" : "heard \(samples.count)" },
                        answers: Echo(), flushAudio: { flush }, record: { log.entries.append($0) })
    }

    func testAutoAnswersInOrderWithHistory() async {
        let e = engine(.auto, Log())
        e.onUtterance(second)
        e.onUtterance([Float](repeating: 0.1, count: 100)) // too short
        await e.end()
        XCTAssertEqual(e.turns.map(\.answer), ["0:heard 16000"])
        XCTAssertEqual(e.heardCount, 1)
    }

    func testManualWaitsForAnswerThenRecordsReply() async throws {
        let log = Log()
        let e = engine(.manual, log, flush: second)
        e.onUtterance(second)
        try await Task.sleep(nanoseconds: 50_000_000)
        XCTAssertTrue(e.turns.isEmpty)
        e.tapAnswer()
        e.onUtterance(second)
        try await Task.sleep(nanoseconds: 200_000_000)
        XCTAssertEqual(e.turns.first?.question, "heard 16000 urgent words")
        await e.end()
        XCTAssertEqual(log.entries.map(\.kind), [.question, .answer, .myAnswer])
        XCTAssertEqual(e.turns.first?.myAnswer, "heard 16000 heard 16000")
    }

    func testMeetAnswerUsesTranscript() async {
        let log = Log()
        let m = MeetEngine(brief: MeetingBrief(), transcribe: { _, _ in "What is the status?" },
                           respond: { p in EventStream { $0.yield(.delta(p.user.contains("status") ? "yes" : "no")); $0.finish() } },
                           flushAudio: { nil }, record: { log.entries.append($0) })
        m.onUtterance(second)
        await m.answer()
        XCTAssertEqual(m.replies.map(\.text), ["yes"])
        XCTAssertEqual(log.entries.map(\.kind), [.question, .answer])
    }
}
