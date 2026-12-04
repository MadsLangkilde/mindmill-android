package dk.langkilde.mindmill.meeting

import dk.langkilde.mindmill.remote.array
import dk.langkilde.mindmill.remote.bool
import dk.langkilde.mindmill.remote.objects
import dk.langkilde.mindmill.remote.obj
import dk.langkilde.mindmill.remote.string
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the Mac suggests after a meeting, from `meeting.get`'s `review`: the notes, what the conversation added, and
 * the entries to create. Nothing is saved until the user files it, and then only what is accepted.
 */
data class MeetingReview(
    val summary: Suggestion?,
    val parts: List<Suggestion>,
    val proposals: List<Proposal>,
    val keepTranscript: Boolean,
    val looking: Boolean,
    val reply: String?,
) {
    data class Suggestion(val id: String, val title: String, val text: String, val accepted: Boolean)

    data class Proposal(
        val id: String,
        val section: String,
        val kind: String?,
        val title: String,
        val summary: String,
        val reason: String?,
        val fromTranscript: Boolean,
        val accepted: Boolean,
    ) {
        val label: String get() = when (section) {
            "backlog" -> if (kind == "bug") "Bug" else "PBI"
            "decisions" -> "Decision"
            "facts" -> "Fact"
            "followups" -> "Follow-up"
            "ideas" -> "Idea"
            "architecture" -> "Architecture"
            "references" -> "Reference"
            "notes" -> "Note"
            else -> section.replaceFirstChar { it.uppercase() }
        }
    }

    val items: List<String> get() = listOfNotNull(summary?.id) + parts.map { it.id } + proposals.map { it.id }

    val acceptedCount: Int get() =
        (if (summary?.accepted == true) 1 else 0) + parts.count { it.accepted } + proposals.count { it.accepted }

    val isEmpty: Boolean get() = items.isEmpty()

    fun accepted(item: String): Boolean = when {
        summary?.id == item -> summary.accepted
        else -> parts.firstOrNull { it.id == item }?.accepted ?: proposals.firstOrNull { it.id == item }?.accepted ?: false
    }

    /** The review with one suggestion accepted or rejected, shown at once while the Mac saves it. */
    fun with(item: String, accepted: Boolean): MeetingReview = copy(
        summary = summary?.let { if (it.id == item) it.copy(accepted = accepted) else it },
        parts = parts.map { if (it.id == item) it.copy(accepted = accepted) else it },
        proposals = proposals.map { if (it.id == item) it.copy(accepted = accepted) else it },
    )

    companion object {
        /** `null` when the meeting isn't waiting for review. */
        fun parse(meeting: JsonObject?): MeetingReview? {
            val r = meeting.obj("review") ?: return null
            fun suggestion(o: JsonObject) = o.string("id")?.let {
                Suggestion(it, o.string("title").orEmpty(), o.string("text").orEmpty(), o.bool("accepted") ?: true)
            }
            return MeetingReview(
                summary = r.obj("summary")?.let(::suggestion),
                parts = r.objects("parts").mapNotNull(::suggestion),
                proposals = r.objects("proposals").mapNotNull { o ->
                    val id = o.string("id") ?: return@mapNotNull null
                    Proposal(
                        id = id, section = o.string("section").orEmpty(), kind = o.string("kind"),
                        title = o.string("title").orEmpty(), summary = o.string("summary").orEmpty(),
                        reason = o.string("reason")?.takeIf { it.isNotBlank() },
                        fromTranscript = o.bool("fromTranscript") ?: false, accepted = o.bool("accepted") ?: true,
                    )
                },
                keepTranscript = r.bool("keepTranscript") ?: true,
                looking = r.bool("looking") ?: false,
                reply = r.string("reply")?.takeIf { it.isNotBlank() },
            )
        }
    }
}

/** One line of a meeting's transcript, from `meeting.get`: plain strings from an older Mac, else `{time, speaker, text}`. */
data class MeetingTranscriptLine(val time: String, val speaker: String, val text: String) {
    companion object {
        fun list(meeting: JsonObject?): List<MeetingTranscriptLine> =
            meeting.array("transcript").mapNotNull { e ->
                when (e) {
                    is JsonObject -> MeetingTranscriptLine(e.string("time").orEmpty(), e.string("speaker").orEmpty(), e.string("text").orEmpty())
                    is JsonPrimitive -> if (e is JsonNull) null else MeetingTranscriptLine("", "", e.content)
                    else -> null
                }
            }.filter { it.text.isNotBlank() }

        fun filter(lines: List<MeetingTranscriptLine>, query: String): List<MeetingTranscriptLine> {
            val q = query.trim()
            return if (q.isEmpty()) lines else lines.filter { it.text.contains(q, ignoreCase = true) || it.speaker.contains(q, ignoreCase = true) }
        }
    }
}
