package com.hearopilot.app.domain.assist

import java.net.URI

/**
 * Port of the desktop's "From the web" section (ModelRouter.js). Lines are judged whole before
 * anything shows: a bullet is kept only if it cites a real result, is not the answer said
 * again, names no platform the question didn't, and is about the question at all.
 */
object WebNotes {
    const val MAX_RESULTS = 5
    const val MIN_RESULT_SCORE = 1.0
    private const val REPEAT_OVERLAP = 0.7
    private const val TITLE_CHARS = 90

    // Starts with a blank line so the rule can never turn the answer's last
    // paragraph into a setext heading
    const val HEADER = "\n\n---\n\n**🌐 From the web**\n\n"

    private val CITATION = Regex("\\[(\\d+)]")
    private val SEARCH_LINE = Regex("^\\s*SEARCH:\\s*(.+)", RegexOption.IGNORE_CASE)
    private val BULLET = Regex("^[-*•]\\s*")
    private val NONE_LINE = Regex("^NONE\\b", RegexOption.IGNORE_CASE)
    private val TOKEN = Regex("[a-z0-9][a-z0-9._/-]*")
    private val TITLE_SPLIT = Regex("\\s+[|·]\\s+")
    private val WHITESPACE = Regex("\\s+")

    private fun ci(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    // Clouds, vendors and distributions that search results often come from (their docs rank
    // well) but that are off-topic unless the question names them.
    private val PLATFORMS = listOf(
        ci("\\b(azure|aks|microsoft entra)\\b") to ci("\\b(azure|aks|microsoft)\\b"),
        ci("\\b(aws|amazon|eks|ecs|ec2|fargate)\\b") to ci("\\b(aws|amazon|eks|ecs|ec2|fargate)\\b"),
        ci("\\b(gcp|google cloud|gke|anthos)\\b") to ci("\\b(gcp|google|gke|anthos)\\b"),
        ci("\\b(huawei|cce)\\b") to ci("\\bhuawei\\b"),
        ci("\\b(alibaba|aliyun|ack)\\b") to ci("\\b(alibaba|aliyun)\\b"),
        ci("\\btencent\\b") to ci("\\btencent\\b"),
        ci("\\b(oracle cloud|oci|oke)\\b") to ci("\\b(oracle|oci|oke)\\b"),
        ci("\\b(ibm cloud|iks)\\b") to ci("\\bibm\\b"),
        ci("\\b(openshift|red hat)\\b") to ci("\\b(openshift|red hat)\\b"),
        ci("\\b(rancher|rke2?|k3s)\\b") to ci("\\b(rancher|rke|k3s)\\b"),
        ci("\\b(digitalocean|linode|vultr)\\b") to ci("\\b(digitalocean|linode|vultr)\\b"),
        ci("\\b(vmware|tanzu)\\b") to ci("\\b(vmware|tanzu)\\b")
    )

    // Question words that say nothing about the topic
    private val GENERIC = setOf(
        "what", "which", "when", "where", "does", "work", "works", "working", "difference",
        "differences", "between", "would", "should", "could", "choose", "about", "explain", "describe",
        "steps", "step", "take", "takes", "tell", "time", "with", "from", "into", "over", "your", "have",
        "there", "their", "them", "they", "this", "that", "these", "those", "other", "than", "then",
        "some", "many", "much", "most", "more", "make", "used", "using", "happen", "happens", "process",
        "mode", "modes", "type", "types", "example"
    )

    /** The decision model's input. An empty question means the user sent a screenshot. */
    fun decisionInput(question: String, answer: String): String = buildString {
        val q = question.trim().take(2000).ifEmpty { "(none - the user sent a screenshot)" }
        append("Question: ").append(q)
        if (answer.isNotEmpty()) append("\n\nAnswer already given (excerpt):\n").append(answer.take(1500))
    }

    /** The search query from the decision model's reply, or null for NO. */
    fun parseDecision(reply: String): String? =
        SEARCH_LINE.find(reply)?.groupValues?.get(1)?.lineSequence()?.first()?.trim()?.takeIf { it.isNotEmpty() }

    /** Strongest usable results, or empty when they are too weak to use. */
    fun usableResults(results: List<WebResult>): List<WebResult> =
        results.filter { it.score >= MIN_RESULT_SCORE }.sortedByDescending { it.score }.take(MAX_RESULTS)

    fun notesInput(question: String, answer: String, results: List<WebResult>): String {
        val sources = results.withIndex().joinToString("\n\n") { (i, r) ->
            val meta = listOfNotNull(r.siteName.takeIf { it.isNotEmpty() }, r.date?.take(10)).joinToString(", ")
            "[${i + 1}] ${r.title}${if (meta.isNotEmpty()) " ($meta)" else ""}\n${r.url}\n${r.summary.take(1500)}"
        }
        val q = question.trim().take(2000).ifEmpty { "(screenshot)" }
        return "Question: $q\n\nAnswer already shown:\n${answer.take(6000)}\n\nSearch results:\n$sources"
    }

    /** Collapses whitespace and cuts to the search API's 128-character limit. */
    fun clip(text: String): String = text.replace(WHITESPACE, " ").trim().take(128)

    /** Cleans one model line. Null when it should be ignored. */
    fun cleanLine(raw: String): String? = raw.trim().replace(BULLET, "").takeIf { it.isNotEmpty() }

    fun isNone(line: String): Boolean = NONE_LINE.containsMatchIn(line)

    /** True when a cleaned line may be shown under the answer. */
    fun keep(line: String, scope: String, answerWords: Set<String>, results: List<WebResult>): Boolean =
        citesResult(line, results.size) &&
            !repeatsAnswer(line, answerWords) &&
            !namesOtherPlatform(line, scope) &&
            !offTopic(line, scope, results)

    /** Lists the cited sources (all of them when none were cited). */
    fun formatSources(section: String, results: List<WebResult>): String {
        val cited = CITATION.findAll(section).map { it.groupValues[1].toInt() }.toSet()
        val lines = results.withIndex()
            .filter { (i, _) -> cited.isEmpty() || (i + 1) in cited }
            .map { (i, r) -> "- [${i + 1}] ${shortTitle(r.title)} — ${hostOf(r.url)}" }
        return if (lines.isEmpty()) "" else "\n\n**Sources**\n\n${lines.joinToString("\n")}"
    }

    /** Lower-cased words of 4+ letters plus any token with a digit (versions, codes, years). */
    fun contentWords(text: String): Set<String> =
        TOKEN.findAll(text.lowercase()).map { it.value }
            .filter { t -> t.length >= 4 || t.any(Char::isDigit) }
            .toSet()

    internal fun citesResult(line: String, count: Int): Boolean =
        CITATION.findAll(line).any { it.groupValues[1].toIntOrNull() in 1..count }

    internal fun repeatsAnswer(line: String, answerWords: Set<String>): Boolean {
        val words = contentWords(line.replace(CITATION, ""))
        if (words.isEmpty()) return true
        return words.count { it in answerWords }.toDouble() / words.size >= REPEAT_OVERLAP
    }

    internal fun namesOtherPlatform(line: String, scope: String): Boolean =
        PLATFORMS.any { (inLine, allowed) -> inLine.containsMatchIn(line) && !allowed.containsMatchIn(scope) }

    // A fact often doesn't repeat the product name ("variables can now be ephemeral [4]"),
    // so a cited page titled after the topic counts too. Skipped when the question has no
    // topic words of its own.
    internal fun offTopic(line: String, scope: String, results: List<WebResult>): Boolean {
        val topic = contentWords(scope).filter { it !in GENERIC }
        if (topic.isEmpty()) return false
        fun mentions(text: String): Boolean {
            val words = contentWords(text)
            return topic.any { w ->
                w in words || words.any { l -> l.startsWith(w) || (w.startsWith(l) && l.length >= 4) }
            }
        }
        if (mentions(line.replace(CITATION, ""))) return false
        val cited = CITATION.findAll(line).mapNotNull { results.getOrNull(it.groupValues[1].toInt() - 1) }
        return cited.none { mentions("${it.title} ${it.url}") }
    }

    private fun shortTitle(title: String): String {
        val first = title.split(TITLE_SPLIT).first().trim()
        return if (first.length > TITLE_CHARS) first.take(TITLE_CHARS - 3).trimEnd() + "..." else first
    }

    private fun hostOf(url: String): String =
        runCatching { URI(url).host?.removePrefix("www.") }.getOrNull() ?: url
}
