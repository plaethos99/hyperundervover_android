import Foundation

extension String {
    /// Kotlin's trim(): whitespace and newlines off both ends.
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }

    var isBlank: Bool { trimmed.isEmpty }

    /// The first `count` characters (Kotlin's take).
    func take(_ count: Int) -> String { count >= self.count ? self : String(prefix(count)) }

    /// Kotlin's lines(): splits on \n, \r\n and \r, keeping empty lines.
    var lines: [String] {
        replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .components(separatedBy: "\n")
    }
}

/// A small wrapper over NSRegularExpression, so patterns read like the Kotlin ones.
struct Re {
    let regex: NSRegularExpression

    init(_ pattern: String, ignoreCase: Bool = false) {
        // Patterns are constants; a bad one is a programming error.
        regex = try! NSRegularExpression(pattern: pattern, options: ignoreCase ? [.caseInsensitive] : [])
    }

    private func range(_ text: String) -> NSRange { NSRange(text.startIndex..., in: text) }

    func contains(_ text: String) -> Bool {
        regex.firstMatch(in: text, range: range(text)) != nil
    }

    func matchesWhole(_ text: String) -> Bool {
        guard let m = regex.firstMatch(in: text, range: range(text)) else { return false }
        return m.range.location == 0 && m.range.length == (text as NSString).length
    }

    /// Group texts of every match (index 0 is the whole match).
    func all(_ text: String) -> [[String]] {
        regex.matches(in: text, range: range(text)).map { m in
            (0..<m.numberOfRanges).map { i in
                guard let r = Range(m.range(at: i), in: text) else { return "" }
                return String(text[r])
            }
        }
    }

    func first(_ text: String) -> [String]? { all(text).first }

    func replace(_ text: String, with template: String) -> String {
        regex.stringByReplacingMatches(in: text, range: range(text), withTemplate: template)
    }

    func split(_ text: String) -> [String] {
        var parts: [String] = []
        var last = text.startIndex
        for m in regex.matches(in: text, range: range(text)) {
            guard let r = Range(m.range, in: text) else { continue }
            parts.append(String(text[last..<r.lowerBound]))
            last = r.upperBound
        }
        parts.append(String(text[last...]))
        return parts
    }
}
