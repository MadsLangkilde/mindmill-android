package dk.langkilde.mindmill.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DiagramsTest {
    @Test
    fun mermaidBlocksAreCutOutOfTheText() {
        val md = "# Arch\n\nIntro\n\n```mermaid\nflowchart LR\n  A --> B\n```\n\nBetween\n\n```kotlin\nval x = 1\n```\n\n~~~ Mermaid\nsequenceDiagram\n  A->>B: hi\n~~~\nEnd"
        val parts = Diagrams.split(md)
        assertEquals(5, parts.size)
        assertEquals(MarkdownPart.Text("# Arch\n\nIntro"), parts[0])
        assertEquals(MarkdownPart.Diagram("flowchart LR\n  A --> B", 0), parts[1])
        assertTrue((parts[2] as MarkdownPart.Text).markdown.contains("```kotlin\nval x = 1\n```"))
        assertEquals(MarkdownPart.Diagram("sequenceDiagram\n  A->>B: hi", 1), parts[3])
        assertEquals(MarkdownPart.Text("End"), parts[4])
        assertEquals(listOf(MarkdownPart.Text("No diagrams")), Diagrams.split("No diagrams"))
        assertEquals(listOf(MarkdownPart.Diagram("graph TD\n  A", 0)), Diagrams.split("```mermaid\ngraph TD\n  A"))
    }

    @Test
    fun theZoomPageGetsTheSourceEscaped() {
        val template = File("src/main/assets/diagram.html").readText()
        val page = Diagrams.page(template, "flowchart LR\n  A --> B<script>", dark = true, thumb = true)
        assertTrue(page.contains("A --&gt; B&lt;script&gt;"))
        assertTrue(page.contains("var forced = 'dark'") && page.contains("'thumb' === 'thumb'"))
        assertFalse(page.contains("{{"))
        assertTrue(page.contains("mermaid@11.4.1"))
    }
}
