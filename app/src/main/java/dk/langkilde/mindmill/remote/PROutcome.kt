package dk.langkilde.mindmill.remote

import kotlinx.serialization.json.JsonObject

/**
 * What became of a Build session's pull request once it merged or closed (`prOutcome` of a session). While [asks],
 * the session offers Archive, Keep and, for the user's own pull request merged into main ([cleanUp]), Archive and
 * Clean Up; answer with `session.prAnswer`.
 */
data class PROutcome(
    val number: Int,
    /** `merged` or `closed`. */
    val state: String,
    val text: String,
    val asks: Boolean,
    val cleanUp: Boolean,
    val question: String,
    val detail: String,
    val url: String?,
    val answer: String?,
) {
    val merged get() = state == "merged"

    companion object {
        const val ARCHIVE = "archive"
        const val CLEAN_UP = "cleanUp"
        const val KEEP = "keep"

        fun parse(o: JsonObject?): PROutcome? {
            val n = o.int("number") ?: return null
            val asks = o.bool("asks") == true
            val cleanUp = o.bool("cleanUp") == true
            return PROutcome(
                number = n, state = o.string("state") ?: "merged", text = o.string("text").orEmpty(), asks = asks, cleanUp = cleanUp,
                question = o.string("question") ?: if (cleanUp) "Archive this session and clean up?" else "Archive this session?",
                detail = o.string("detail").orEmpty(), url = o.string("url")?.takeIf { it.isNotBlank() }, answer = o.string("answer"),
            )
        }
    }
}
