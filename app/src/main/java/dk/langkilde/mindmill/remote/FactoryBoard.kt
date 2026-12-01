package dk.langkilde.mindmill.remote

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A factory's board as the Mac shows it (`factory.board`): its lanes, what's in main, and what it does now. */
data class FactoryBoard(
    val id: String,
    val name: String,
    val status: String,
    val summary: String,
    val delivers: String,
    val main: MainState,
    val lanes: List<Lane>,
    val checkedAt: Double?,
) {
    data class MainState(
        val branch: String,
        val inMain: List<Int>,
        val waiting: List<Int>,
        val branchOnly: List<Int>,
        val text: String,
    )

    data class Lane(
        val id: String,
        val title: String,
        val caption: String,
        val count: Int,
        val cards: List<Card>,
        val empty: String,
        val more: Int,
    ) {
        val needsYou get() = id == NEEDS_YOU
    }

    data class Card(
        val workItem: Int,
        val title: String,
        val scope: String,
        /** `task`: the factory works or worked on it; `next`: it would take it. */
        val kind: String,
        val lane: String,
        val bug: Boolean,
        val url: String?,
        val strategy: String?,
        val now: String?,
        val outcome: String?,
        val busy: Boolean,
        val active: Boolean,
        val session: String?,
        val sessionTitle: String?,
        val helpers: Int,
        val questions: Int,
        val unassigned: Boolean,
        val continues: Boolean,
        val started: Double?,
        val waits: Waits?,
        val landing: Landing?,
    ) {
        val isTask get() = kind == "task"
    }

    /** Why a card needs the user: a factory question, a question its session ended with, or something it was refused. */
    data class Waits(val kind: String, val text: String, val options: List<String>, val question: String?) {
        val title: String get() = when (kind) {
            "question" -> "The factory asks you"
            "blocked" -> "It needs your OK"
            else -> "Its session asks you"
        }
    }

    /** Where a card's code is: in main, in a pull request, only on a branch, or nowhere yet. */
    data class Landing(
        val state: String,
        val title: String,
        val detail: String,
        val main: String,
        val branch: String?,
        val prNumber: Int?,
        val prUrl: String?,
        val prState: String?,
        val after: Int?,
        val unpushed: Int,
        val uncommitted: Boolean,
    ) {
        val inMain get() = state == "main"
        /** On a branch of its own that main doesn't have: testing it means testing its own version. */
        val testOwnVersion get() = state in setOf("pullRequest", "pushed", "local", "mergedElsewhere")

        companion object {
            /** A board card's or a Build session's `landing`. */
            fun parse(l: JsonObject) = Landing(
                state = l.string("state") ?: "unknown", title = l.string("title").orEmpty(), detail = l.string("detail").orEmpty(),
                main = l.string("main") ?: "main", branch = l.string("branch"),
                prNumber = l.obj("pr").int("number"), prUrl = l.obj("pr").string("url")?.takeIf { it.isNotBlank() },
                prState = l.obj("pr").string("state"), after = l.obj("after").int("number"),
                unpushed = l.int("unpushed") ?: 0, uncommitted = l.bool("uncommitted") == true,
            )
        }
    }

    fun lane(id: String): Lane? = lanes.firstOrNull { it.id == id }
    fun card(workItem: Int): Card? = lanes.asSequence().flatMap { it.cards }.firstOrNull { it.workItem == workItem }
    val needsYou: Int get() = lane(NEEDS_YOU)?.count ?: 0

    companion object {
        const val NEEDS_YOU = "needsYou"
        val LANES = listOf("upNext", "working", NEEDS_YOU, "review", "done")

        fun parse(o: JsonObject): FactoryBoard {
            val f = o.obj("factory")
            val main = o.obj("main")
            return FactoryBoard(
                id = f.text("id").orEmpty(), name = f.string("name") ?: "Factory", status = f.string("status") ?: "never",
                summary = o.string("summary").orEmpty(), delivers = o.obj("rules").string("delivers").orEmpty(),
                main = MainState(
                    branch = main.string("branch") ?: "main", inMain = main.ints("inMain"), waiting = main.ints("waiting"),
                    branchOnly = main.ints("branchOnly"), text = main.string("text").orEmpty(),
                ),
                lanes = o.objects("lanes").map(::lane).sortedBy { LANES.indexOf(it.id).let { i -> if (i < 0) LANES.size else i } },
                checkedAt = o.double("checked"),
            )
        }

        private fun lane(o: JsonObject) = Lane(
            id = o.string("id").orEmpty(), title = o.string("title").orEmpty(), caption = o.string("caption").orEmpty(),
            count = o.int("count") ?: o.objects("cards").size, cards = o.objects("cards").mapNotNull(::card),
            empty = o.string("empty") ?: "Nothing.", more = o.int("more") ?: 0,
        )

        private fun card(o: JsonObject): Card? {
            val id = o.int("workItem") ?: return null
            return Card(
                workItem = id, title = o.string("title").orEmpty(), scope = o.string("scope").orEmpty(),
                kind = o.string("kind") ?: "task", lane = o.string("lane").orEmpty(), bug = o.bool("bug") == true,
                url = o.string("url")?.takeIf { it.isNotBlank() }, strategy = o.string("strategy")?.takeIf { it.isNotBlank() },
                now = o.string("now")?.takeIf { it.isNotBlank() }, outcome = o.string("outcome"),
                busy = o.bool("busy") == true, active = o.bool("active") ?: true,
                session = o.string("session"), sessionTitle = o.string("sessionTitle"), helpers = o.int("helpers") ?: 0,
                questions = o.int("questions") ?: 0, unassigned = o.bool("unassigned") == true, continues = o.bool("continues") == true,
                started = o.double("started"),
                waits = o.obj("waits")?.let { w ->
                    Waits(w.string("kind") ?: "session", w.string("text").orEmpty(), w.strings("options"), w.string("question"))
                },
                landing = o.obj("landing")?.let(Landing::parse),
            )
        }

        private fun JsonObject?.ints(key: String): List<Int> = array(key).mapNotNull { (it as? JsonPrimitive)?.intOrNull }
    }
}
