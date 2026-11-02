package com.hearopilot.app.domain.model

/**
 * The meeting brief: who the user is and what they bring to this meeting.
 *
 * Fed to every Live Assist reply and drives name-mention alerts. The last brief is
 * remembered, so only the parts that change between meetings (agenda, status) need editing.
 *
 * @property name How people address the user, e.g. "Chaithanya"
 * @property nicknames Other names speech recognition or colleagues may use, e.g. "Chai", "CC"
 * @property role Role and background, e.g. "Backend lead on the payments team"
 * @property agenda Agenda for this meeting, one item per line
 * @property workStatus What the user is working on and how far along it is
 * @property notes Anything else the user may be asked about: numbers, decisions, links
 */
data class MeetingBrief(
    val name: String = "",
    val nicknames: List<String> = emptyList(),
    val role: String = "",
    val agenda: String = "",
    val workStatus: String = "",
    val notes: String = ""
) {
    /** Trims fields, caps their length and drops empty or duplicate nicknames. */
    fun normalized(): MeetingBrief {
        val cleanName = name.clip()
        val seen = mutableSetOf(cleanName.lowercase())
        val cleanNicknames = nicknames
            .map { it.trim() }
            .filter { it.isNotEmpty() && seen.add(it.lowercase()) }
            .take(MAX_NICKNAMES)
        return MeetingBrief(
            name = cleanName,
            nicknames = cleanNicknames,
            role = role.clip(),
            agenda = agenda.clip(),
            workStatus = workStatus.clip(),
            notes = notes.clip()
        )
    }

    /** The name plus nicknames, i.e. everything that should trigger an alert. */
    fun names(): List<String> = (listOf(name) + nicknames).filter { it.isNotBlank() }

    fun isEmpty(): Boolean =
        names().isEmpty() && role.isBlank() && agenda.isBlank() && workStatus.isBlank() && notes.isBlank()

    /** Agenda lines with list markers ("1.", "2)", "-", "*", "•") removed. */
    fun agendaItems(): List<String> = agenda.lines()
        .map { stripListMarker(it.trim()).trim() }
        .filter { it.isNotEmpty() }

    companion object {
        const val MAX_FIELD_CHARS = 20_000
        const val MAX_NICKNAMES = 10

        private fun String.clip(): String = trim().take(MAX_FIELD_CHARS)

        /** "1. Item", "2) Item", "- Item", "* Item", "• Item" → "Item"; other text unchanged. */
        internal fun stripListMarker(line: String): String {
            if (line.isNotEmpty() && line[0] in "-*•") return line.substring(1)
            val digits = line.takeWhile { it.isDigit() }.length
            if (digits > 0 && line.length > digits && line[digits] in ".)") {
                return line.substring(digits + 1)
            }
            return line
        }
    }
}
