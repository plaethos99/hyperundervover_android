import Foundation

/// Port of the desktop's "From the web" section (ModelRouter.js), via the Android WebNotes.
/// A bullet is kept only if it cites a real result, is not the answer said again, names no
/// platform the question didn't, and is about the question at all.
public enum WebNotes {
    public static let maxResults = 5
    public static let minResultScore = 1.0
    static let repeatOverlap = 0.7
    static let titleChars = 90

    // Starts with a blank line so the rule can never turn the answer's last paragraph into a
    // setext heading
    public static let header = "\n\n---\n\n**🌐 From the web**\n\n"

    static let citation = Re("\\[(\\d+)]")
    static let searchLine = Re("^\\s*SEARCH:\\s*(.+)", ignoreCase: true)
    static let bullet = Re("^[-*•]\\s*")
    static let noneLine = Re("^NONE\\b", ignoreCase: true)
    static let token = Re("[a-z0-9][a-z0-9._/-]*")
    static let titleSplit = Re("\\s+[|·]\\s+")
    static let whitespace = Re("\\s+")

    // Clouds, vendors and distributions whose docs rank well in search results but are
    // off-topic unless the question names them.
    static let platforms: [(Re, Re)] = [
        (Re("\\b(azure|aks|microsoft entra)\\b", ignoreCase: true), Re("\\b(azure|aks|microsoft)\\b", ignoreCase: true)),
        (Re("\\b(aws|amazon|eks|ecs|ec2|fargate)\\b", ignoreCase: true), Re("\\b(aws|amazon|eks|ecs|ec2|fargate)\\b", ignoreCase: true)),
        (Re("\\b(gcp|google cloud|gke|anthos)\\b", ignoreCase: true), Re("\\b(gcp|google|gke|anthos)\\b", ignoreCase: true)),
        (Re("\\b(huawei|cce)\\b", ignoreCase: true), Re("\\bhuawei\\b", ignoreCase: true)),
        (Re("\\b(alibaba|aliyun|ack)\\b", ignoreCase: true), Re("\\b(alibaba|aliyun)\\b", ignoreCase: true)),
        (Re("\\btencent\\b", ignoreCase: true), Re("\\btencent\\b", ignoreCase: true)),
        (Re("\\b(oracle cloud|oci|oke)\\b", ignoreCase: true), Re("\\b(oracle|oci|oke)\\b", ignoreCase: true)),
        (Re("\\b(ibm cloud|iks)\\b", ignoreCase: true), Re("\\bibm\\b", ignoreCase: true)),
        (Re("\\b(openshift|red hat)\\b", ignoreCase: true), Re("\\b(openshift|red hat)\\b", ignoreCase: true)),
        (Re("\\b(rancher|rke2?|k3s)\\b", ignoreCase: true), Re("\\b(rancher|rke|k3s)\\b", ignoreCase: true)),
        (Re("\\b(digitalocean|linode|vultr)\\b", ignoreCase: true), Re("\\b(digitalocean|linode|vultr)\\b", ignoreCase: true)),
        (Re("\\b(vmware|tanzu)\\b", ignoreCase: true), Re("\\b(vmware|tanzu)\\b", ignoreCase: true))
    ]

    // Question words that say nothing about the topic
    static let generic: Set<String> = [
        "what", "which", "when", "where", "does", "work", "works", "working", "difference",
        "differences", "between", "would", "should", "could", "choose", "about", "explain", "describe",
        "steps", "step", "take", "takes", "tell", "time", "with", "from", "into", "over", "your", "have",
        "there", "their", "them", "they", "this", "that", "these", "those", "other", "than", "then",
        "some", "many", "much", "most", "more", "make", "used", "using", "happen", "happens", "process",
        "mode", "modes", "type", "types", "example"
    ]

    /// The decision model's input. An empty question means the user sent a screenshot.
    public static func decisionInput(question: String, answer: String) -> String {
        let q = question.trimmed.take(2000)
        var out = "Question: " + (q.isEmpty ? "(none - the user sent a screenshot)" : q)
        if !answer.isEmpty { out += "\n\nAnswer already given (excerpt):\n" + answer.take(1500) }
        return out
    }

    /// The search query from the decision model's reply, or nil for NO.
    public static func parseDecision(_ reply: String) -> String? {
        guard let groups = searchLine.first(reply), groups.count > 1 else { return nil }
        let query = (groups[1].lines.first ?? "").trimmed
        return query.isEmpty ? nil : query
    }

    /// Strongest usable results, or empty when they are too weak to use.
    public static func usableResults(_ results: [WebResult]) -> [WebResult] {
        Array(results.filter { $0.score >= minResultScore }.sorted { $0.score > $1.score }.prefix(maxResults))
    }

    public static func notesInput(question: String, answer: String, results: [WebResult]) -> String {
        let sources = results.enumerated().map { i, r -> String in
            let meta = [r.siteName.isEmpty ? nil : r.siteName, r.date.map { $0.take(10) }]
                .compactMap { $0 }.joined(separator: ", ")
            return "[\(i + 1)] \(r.title)\(meta.isEmpty ? "" : " (\(meta))")\n\(r.url)\n\(r.summary.take(1500))"
        }.joined(separator: "\n\n")
        let q = question.trimmed.take(2000)
        return "Question: \(q.isEmpty ? "(screenshot)" : q)\n\nAnswer already shown:\n\(answer.take(6000))\n\nSearch results:\n\(sources)"
    }

    /// Collapses whitespace and cuts to the search API's 128-character limit.
    public static func clip(_ text: String) -> String {
        whitespace.replace(text, with: " ").trimmed.take(128)
    }

    /// Cleans one model line. Nil when it should be ignored.
    public static func cleanLine(_ raw: String) -> String? {
        let line = bullet.replace(raw.trimmed, with: "")
        return line.isEmpty ? nil : line
    }

    public static func isNone(_ line: String) -> Bool { noneLine.contains(line) }

    /// True when a cleaned line may be shown under the answer.
    public static func keep(_ line: String, scope: String, answerWords: Set<String>, results: [WebResult]) -> Bool {
        citesResult(line, count: results.count) &&
            !repeatsAnswer(line, answerWords: answerWords) &&
            !namesOtherPlatform(line, scope: scope) &&
            !offTopic(line, scope: scope, results: results)
    }

    /// Lists the cited sources (all of them when none were cited).
    public static func formatSources(_ section: String, results: [WebResult]) -> String {
        let cited = Set(citation.all(section).compactMap { Int($0[1]) })
        let lines = results.enumerated()
            .filter { i, _ in cited.isEmpty || cited.contains(i + 1) }
            .map { i, r in "- [\(i + 1)] \(shortTitle(r.title)) — \(hostOf(r.url))" }
        return lines.isEmpty ? "" : "\n\n**Sources**\n\n" + lines.joined(separator: "\n")
    }

    /// Lower-cased words of 4+ letters plus any token with a digit (versions, codes, years).
    public static func contentWords(_ text: String) -> Set<String> {
        Set(token.all(text.lowercased()).map { $0[0] }.filter { t in t.count >= 4 || t.contains { $0.isNumber } })
    }

    static func citesResult(_ line: String, count: Int) -> Bool {
        citation.all(line).contains { groups in
            guard let n = Int(groups[1]) else { return false }
            return n >= 1 && n <= count
        }
    }

    static func repeatsAnswer(_ line: String, answerWords: Set<String>) -> Bool {
        let words = contentWords(citation.replace(line, with: ""))
        if words.isEmpty { return true }
        return Double(words.filter { answerWords.contains($0) }.count) / Double(words.count) >= repeatOverlap
    }

    static func namesOtherPlatform(_ line: String, scope: String) -> Bool {
        platforms.contains { inLine, allowed in inLine.contains(line) && !allowed.contains(scope) }
    }

    // A fact often doesn't repeat the product name ("variables can now be ephemeral [4]"), so a
    // cited page titled after the topic counts too. Skipped when the question has no topic words.
    static func offTopic(_ line: String, scope: String, results: [WebResult]) -> Bool {
        let topic = contentWords(scope).filter { !generic.contains($0) }
        if topic.isEmpty { return false }
        func mentions(_ text: String) -> Bool {
            let words = contentWords(text)
            return topic.contains { w in
                words.contains(w) || words.contains { l in l.hasPrefix(w) || (w.hasPrefix(l) && l.count >= 4) }
            }
        }
        if mentions(citation.replace(line, with: "")) { return false }
        let cited = citation.all(line).compactMap { groups -> WebResult? in
            guard let n = Int(groups[1]), n >= 1, n <= results.count else { return nil }
            return results[n - 1]
        }
        return !cited.contains { mentions("\($0.title) \($0.url)") }
    }

    static func shortTitle(_ title: String) -> String {
        let first = (titleSplit.split(title).first ?? title).trimmed
        guard first.count > titleChars else { return first }
        return String(first.prefix(titleChars - 3)).trimmingCharacters(in: .whitespaces) + "..."
    }

    static func hostOf(_ url: String) -> String {
        guard let host = URL(string: url)?.host else { return url }
        return host.hasPrefix("www.") ? String(host.dropFirst(4)) : host
    }
}
