package com.hearopilot.app.domain.usecase.liveassist

import com.hearopilot.app.domain.model.NameMention
import com.hearopilot.app.domain.model.TranscriptionSegment

/**
 * Watches the live transcript for the user's name (from the meeting brief) and raises
 * an alert. It never generates an answer: the user decides when to press Answer.
 *
 * Not thread-safe; call from a single coroutine (the transcript collector).
 *
 * @param cooldownMillis One alert per burst of mentions ("Chai, ... right, Chai?")
 * @param clock Current time in ms, injectable for tests
 */
class NameMentionDetector(
    private val cooldownMillis: Long = DEFAULT_COOLDOWN_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var lastAlertAt: Long? = null

    /** Returns a mention to alert on, or null when no name matched or the cooldown is active. */
    fun check(segment: TranscriptionSegment, names: List<String>): NameMention? {
        val matched = findMention(segment.text, names) ?: return null
        val now = clock()
        lastAlertAt?.let { if (now - it < cooldownMillis) return null }
        lastAlertAt = now
        return NameMention(matched = matched, text = segment.text, timestamp = segment.timestamp)
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 8_000L

        /**
         * Returns the first of [names] mentioned in [text], allowing for speech-recognition
         * misspellings and names split or merged across words.
         */
        fun findMention(text: String, names: List<String>): String? {
            val spoken = words(text)
            return names.firstOrNull { name ->
                val nameWords = words(name)
                if (nameWords.isEmpty()) return@firstOrNull false
                val target = nameWords.joinToString("")
                val allowed = tolerance(target.length)
                // Compare against windows one word shorter/longer too, so
                // "Chai Thanya" or "MaryAnn" still match.
                listOf(nameWords.size - 1, nameWords.size, nameWords.size + 1)
                    .filter { it > 0 }
                    .any { size ->
                        spoken.windowed(size).any { window ->
                            val candidate = window.joinToString("")
                            kotlin.math.abs(candidate.length - target.length) <= allowed &&
                                levenshtein(candidate, target) <= allowed
                        }
                    }
            }
        }

        private fun words(text: String): List<String> =
            text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

        /**
         * Edits tolerated for a name of this length. Short names must match exactly
         * ("Chai" must not fire on "chat"); longer ones absorb recognition errors
         * ("Chaithanya" heard as "Chaitanya").
         */
        private fun tolerance(length: Int): Int = when {
            length <= 4 -> 0
            length <= 7 -> 1
            else -> 2
        }

        internal fun levenshtein(a: String, b: String): Int {
            val row = IntArray(b.length + 1) { it }
            for (i in a.indices) {
                var prevDiag = row[0]
                row[0] = i + 1
                for (j in b.indices) {
                    val cost = if (a[i] == b[j]) 0 else 1
                    val next = minOf(row[j + 1] + 1, row[j] + 1, prevDiag + cost)
                    prevDiag = row[j + 1]
                    row[j + 1] = next
                }
            }
            return row[b.length]
        }
    }
}
