package dk.langkilde.mindmill.remote

/** Markdown cut into text and the Mermaid diagrams in it, so the phone can draw the diagrams instead of their code. */
sealed interface MarkdownPart {
    data class Text(val markdown: String) : MarkdownPart
    data class Diagram(val source: String, val index: Int) : MarkdownPart
}

object Diagrams {
    /** Text and ```mermaid blocks in order; an unclosed block runs to the end, as on the Mac. */
    fun split(markdown: String): List<MarkdownPart> {
        val out = mutableListOf<MarkdownPart>()
        val text = StringBuilder()
        var diagram: StringBuilder? = null
        var fence = ""
        var n = 0
        fun flushText() {
            if (text.isNotBlank()) out += MarkdownPart.Text(text.toString().trim('\n'))
            text.clear()
        }
        for (line in markdown.replace("\r\n", "\n").split("\n")) {
            val t = line.trimStart()
            val d = diagram
            if (d == null) {
                val f = t.takeWhile { it == '`' || it == '~' }
                if (f.length >= 3 && f.all { it == f[0] } && t.drop(f.length).trim().lowercase() == "mermaid") {
                    flushText()
                    diagram = StringBuilder()
                    fence = f
                } else {
                    text.append(line).append('\n')
                }
            } else if (t.startsWith(fence) && t.trim().all { it == fence[0] }) {
                out += MarkdownPart.Diagram(d.toString().trimEnd('\n'), n++)
                diagram = null
            } else {
                d.append(line).append('\n')
            }
        }
        diagram?.let { out += MarkdownPart.Diagram(it.toString().trimEnd('\n'), n) }
        flushText()
        return out
    }

    /** The zoomable page (assets/diagram.html, the same page the Mac shows) for [source]. */
    fun page(template: String, source: String, dark: Boolean, thumb: Boolean): String = template
        .replace("{{THEME}}", if (dark) "dark" else "light")
        .replace("{{MODE}}", if (thumb) "thumb" else "full")
        .replace("{{SOURCE}}", source.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
}
