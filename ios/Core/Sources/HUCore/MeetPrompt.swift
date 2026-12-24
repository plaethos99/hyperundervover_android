import Foundation

/// What the user tells the app about themselves for Meet mode.
public struct MeetingBrief: Codable, Equatable, Sendable {
    public var name: String
    public var nicknames: [String]
    public var role: String
    public var agenda: String
    public var workStatus: String
    public var notes: String

    public init(name: String = "", nicknames: [String] = [], role: String = "", agenda: String = "",
                workStatus: String = "", notes: String = "") {
        self.name = name
        self.nicknames = nicknames
        self.role = role
        self.agenda = agenda
        self.workStatus = workStatus
        self.notes = notes
    }

    public var names: [String] {
        ([name] + nicknames).map(\.trimmed).filter { !$0.isEmpty }
    }

    public var isEmpty: Bool {
        names.isEmpty && role.isBlank && agenda.isBlank && workStatus.isBlank && notes.isBlank
    }
}

/// One line heard in Meet mode.
public struct MeetSegment: Equatable, Sendable {
    public var text: String
    public var atMillis: Int64

    public init(text: String, atMillis: Int64) {
        self.text = text
        self.atMillis = atMillis
    }
}

/// An earlier reply in the same meeting. `atMillis` is from the start of the meeting.
public struct MeetReply: Equatable, Sendable {
    public var text: String
    public var atMillis: Int64
    public var failed: Bool

    public init(text: String, atMillis: Int64, failed: Bool = false) {
        self.text = text
        self.atMillis = atMillis
        self.failed = failed
    }
}

/// A prompt for one Answer press in Meet mode. `stablePrefix` is the start of `user` that only
/// grows between presses, so providers can reuse their prompt cache.
public struct MeetPrompt: Equatable, Sendable {
    public var system: String
    public var stablePrefix: String
    public var user: String
}

/// Port of the Android LiveAssistPromptBuilder (cloud part): the short spoken reply.
public enum MeetPromptBuilder {
    public static let transcriptChars = 600_000
    public static let maxTokens = 600
    static let maxPreviousReplies = 5
    static let maxPreviousReplyChars = 800

    public static func build(brief: MeetingBrief, meetingName: String?, segments: [MeetSegment],
                             startMillis: Int64, previous: [MeetReply], guidance: String = "") -> MeetPrompt {
        var system =
            "You are HyperUndercover Live Assist. The user is in a meeting right now and reads your reply " +
            "while the meeting continues, often to say it out loud.\n" +
            "You receive the transcript so far. It comes from speech recognition: there are no " +
            "speaker labels, people talk over each other, and some words are misheard or garbled.\n" +
            "Rules:\n" +
            "- Ground everything in the transcript and the user's brief below. If neither covers " +
            "something, say so in a few words; mark anything from general knowledge as such.\n" +
            "- Never invent what someone said, numbers, dates, progress or commitments.\n" +
            "- Be brief and scannable. Plain text only; simple '-' bullets are fine. No headings or tables.\n" +
            "- Reply in the language of the meeting unless the user writes in another language."
        system += briefText(brief)

        let (transcript, truncated) = renderTranscript(segments, startMillis: startMillis, maxChars: transcriptChars)
        var stable = ""
        if let name = meetingName?.trimmed, !name.isEmpty { stable += "Meeting: \(name)\n" }
        stable += "Transcript so far ([mm:ss] from the start of the recording):\n"
        if truncated { stable += "(earlier part omitted for length)\n" }
        stable += "<transcript>\n\(transcript)\n</transcript>\n\n"

        var user = stable
        let earlier = renderPrevious(previous)
        if !earlier.isEmpty {
            user += "Replies already shown to the user in this meeting (build on these; don't repeat " +
                "them unless the same thing is asked again):\n"
            user += earlier + "\n"
        }
        user +=
            "The user just pressed Answer: they need something to say right now.\n" +
            "1. Find the most recent question, request or point the user should respond to, " +
            "near the end of the transcript: addressed to them by name, to \"you\", or to the " +
            "group. Look through crosstalk and garbled words.\n" +
            "2. Write what the user can say now: first person, 2-4 natural spoken sentences, " +
            "using facts from their brief (progress, numbers, dates, blockers).\n" +
            "3. Then up to 3 short '-' bullets with the key facts to mention.\n" +
            "If several questions came at once, answer the most recent or most important " +
            "first and add one line on each other one. If the transcript is too unclear to " +
            "tell what was asked, say so in a few words and give one short clarifying line " +
            "the user can say. If the meeting moved on since an earlier reply, answer the new " +
            "point."
        let extra = guidance.trimmed
        if !extra.isEmpty { user += "\nExtra guidance from the user: \(extra)" }
        return MeetPrompt(system: system, stablePrefix: stable, user: user)
    }

    static func briefText(_ brief: MeetingBrief) -> String {
        if brief.isEmpty { return "" }
        var out = "\n\n<user_brief>\n"
        if !brief.names.isEmpty { out += "Name: \(brief.names.joined(separator: " / "))\n" }
        for (title, value) in [
            ("Role", brief.role),
            ("Meeting agenda", brief.agenda),
            ("What I'm working on and progress", brief.workStatus),
            ("Notes", brief.notes)
        ] where !value.isBlank {
            out += "\(title):\n\(value)\n"
        }
        out += "</user_brief>\nWhen speaking for the user, use their brief as their own knowledge."
        return out
    }

    public static func formatTime(_ offsetMillis: Int64) -> String {
        let total = Int(max(offsetMillis / 1000, 0))
        let h = total / 3600, m = (total / 60) % 60, s = total % 60
        return h > 0 ? String(format: "%ld:%02ld:%02ld", h, m, s) : String(format: "%02ld:%02ld", m, s)
    }

    /// Renders transcript lines, keeping the most recent ones if over `maxChars`.
    static func renderTranscript(_ segments: [MeetSegment], startMillis: Int64, maxChars: Int) -> (String, Bool) {
        let rendered = segments.filter { !$0.text.isBlank }
            .map { "[\(formatTime($0.atMillis - startMillis))] \($0.text.trimmed)" }
        var total = 0
        var firstKept = rendered.count
        for i in rendered.indices.reversed() {
            if total + rendered[i].count + 1 > maxChars { break }
            total += rendered[i].count + 1
            firstKept = i
        }
        return (rendered[firstKept...].joined(separator: "\n"), firstKept > 0)
    }

    static func renderPrevious(_ previous: [MeetReply]) -> String {
        previous.filter { !$0.failed && !$0.text.isBlank }
            .suffix(maxPreviousReplies)
            .map { "[\(formatTime($0.atMillis))] (Answer button) \($0.text.trimmed.take(maxPreviousReplyChars))\n" }
            .joined()
    }
}
