import Foundation

/// Builds system prompts and user messages the same way the desktop app does:
/// custom prompt if saved, otherwise the built-in prompt, then the resume block on the end.
/// A line-for-line port of the Android AssistPrompts.
public enum AssistPrompts {
    static let resumeMark = "{{RESUME}}"
    static let cameraLine =
        "This is a photo taken with a phone camera; ignore glare, perspective and the device bezel."

    /// Desktop withResumeContext(): the prompt unchanged, plus the block when a resume is saved.
    public static func withResume(_ prompts: DesktopPrompts, _ systemPrompt: String?, resume: String) -> String? {
        let clean = resume.trimmed
        if clean.isEmpty { return systemPrompt }
        let block = prompts.resumeBlock.replacingOccurrences(of: resumeMark, with: clean)
        guard let system = systemPrompt, !system.isEmpty else { return block }
        return "\(system)\n\n\(block)"
    }

    /// The system prompt for voice and typed interview answers.
    public static func interviewSystem(_ prompts: DesktopPrompts, _ context: AssistContext) -> String {
        let custom = context.customPrompt.trimmed
        let base = custom.isEmpty ? prompts.system : custom
        let withSkill = context.skillPrompt.isBlank ? base : "\(base)\n\n\(context.skillPrompt.trimmed)"
        return withResume(prompts, withSkill, resume: context.resume) ?? ""
    }

    /// AI chat and screenshots send no persona on desktop, only the resume block if there is one.
    public static func plainSystem(_ prompts: DesktopPrompts, _ context: AssistContext) -> String? {
        withResume(prompts, nil, resume: context.resume)
    }

    /// Desktop buildPromptWithJD(). The "30 years" line is left out when a resume is loaded,
    /// because the resume block says years of experience come from the resume.
    public static func withJobDescription(_ text: String, _ context: AssistContext) -> String {
        let jd = context.jobDescription.trimmed
        if jd.isEmpty { return text }
        var out = "JOB DESCRIPTION CONTEXT:\n\(jd)\n\n---\n\n"
        if context.resume.isBlank {
            out += "IMPORTANT: You are responding as a candidate with 30 years of experience who perfectly matches this job description. "
        }
        out += "Tailor your response to the specific technologies, requirements, and responsibilities mentioned in the JD.\n\n"
        out += "Current question: \(text)"
        return out
    }

    /// The instruction sent with an image, as in ModelRouter.analyzeScreenshot().
    public static func visionInstruction(_ prompts: DesktopPrompts, _ context: AssistContext,
                                         userPrompt: String, fromCamera: Bool) -> String {
        let task = fromCamera ? "\(prompts.vision)\n\n\(cameraLine)" : prompts.vision
        let text = userPrompt.isBlank ? task : "User Context: \(userPrompt.trimmed)\n\nTask: \(task)"
        let jd = context.jobDescription.trimmed
        return jd.isEmpty ? text : "\(text)\n\nJOB DESCRIPTION CONTEXT:\n\(jd)"
    }
}

/// The desktop's isTranscriptJunk(): drops Whisper hallucinations and non-speech.
public enum JunkFilter {
    static let hallucinations: Set<String> = [
        "thank you.", "thank you", "uh-huh.", "uh-huh",
        "thanks for watching.", "thanks for watching", "bye.",
        "subtitles", "subtitles by", "you", "i", ".", "...", "ok.", "ok"
    ]
    static let onlyPunctuation = Re("^[\\s.?!,;:]+$")

    public static func isJunk(_ text: String?) -> Bool {
        guard let text else { return true }
        let clean = text.trimmed.lowercased()
        return clean.count < 3 || hallucinations.contains(clean) || onlyPunctuation.matchesWhole(clean)
    }
}

/// One labelled part of an answer, shown as blocks like the desktop response window.
public struct AnswerSection: Equatable, Sendable {
    public var title: String?
    public var body: String
}

public enum AnswerSections {
    static let labels = ["SHORT ANSWER", "🔍 DETAILED ANALYSIS", "✅ CLOSING REMARKS"]
    static let webRule = "---"

    /// Splits on the three desktop labels. Text before the first label has no title.
    public static func split(_ answer: String) -> [AnswerSection] {
        var sections: [AnswerSection] = []
        var title: String?
        var body = ""
        func close() {
            let text = body.trimmed
            if !text.isEmpty || title != nil { sections.append(AnswerSection(title: title, body: text)) }
            body = ""
        }
        for line in answer.lines {
            let trimmed = line.trimmed.trimmingCharacters(in: CharacterSet(charactersIn: "*# "))
            let label = labels.first { $0.caseInsensitiveCompare(trimmed) == .orderedSame }
            if let label {
                close()
                title = label
            } else if line.trimmed == webRule {
                close()
                title = nil
            } else {
                body += line + "\n"
            }
        }
        close()
        return sections
    }
}

/// The desktop session transcript's plain-text layout, used for analysis and export.
public enum TranscriptText {
    static let maxChars = 400_000

    static func stamp(_ millis: Int64) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "HH:mm:ss"
        return formatter.string(from: Date(timeIntervalSince1970: Double(millis) / 1000))
    }

    /// For the analysis model: keeps the newest part if a session is extremely long.
    public static func forAnalysis(_ entries: [TranscriptEntry]) -> String {
        let text = entries.map { "[\(stamp($0.atMillis))] \($0.kind.label)\n\($0.text)" }.joined(separator: "\n\n")
        return text.count > maxChars ? String(text.suffix(maxChars)) : text
    }

    /// For export: the same layout as the desktop's session-*.txt files.
    public static func forExport(title: String, entries: [TranscriptEntry], analysis: String?) -> String {
        let rule = String(repeating: "=", count: 60)
        let dash = String(repeating: "-", count: 60)
        var out = "HyperUndercover session - \(title)\n\(rule)\n"
        for e in entries {
            out += e.kind == .question ? "\n\(dash)\n" : "\n"
            let label = e.kind == .question && e.fromImage ? "QUESTION (screenshot)" : e.kind.label
            out += "[\(stamp(e.atMillis))] \(label)\n\(e.text)\n"
        }
        if let analysis, !analysis.isBlank {
            out += "\n\(rule)\nSession analysis\n\n\(analysis.trimmed)\n"
        }
        return out
    }
}
