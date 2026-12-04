package dk.langkilde.mindmill.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dk.langkilde.mindmill.remote.Diagrams
import dk.langkilde.mindmill.remote.MarkdownPart

/** Markdown with its Mermaid diagrams drawn (tap one to open it large and zoom) instead of shown as code. */
@Composable
fun MarkdownWithDiagrams(markdown: String, title: String, nav: Nav, style: TextStyle = MaterialTheme.typography.bodyMedium, modifier: Modifier = Modifier) {
    val parts = remember(markdown) { Diagrams.split(markdown) }
    val count = parts.count { it is MarkdownPart.Diagram }
    Column(modifier) {
        parts.forEach { p ->
            when (p) {
                is MarkdownPart.Text -> SelectionContainer { Text(markdownish(p.markdown), style = style, modifier = Modifier.padding(vertical = 4.dp)) }
                is MarkdownPart.Diagram -> DiagramCard(p.source) {
                    nav.go(Screen.Diagram(if (count > 1) "$title · diagram ${p.index + 1}" else title, p.source))
                }
            }
        }
    }
}

/** A diagram drawn to fit, as a card; tapping it, or Open larger, opens it full screen. */
@Composable
fun DiagramCard(source: String, onOpen: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column {
            Box(Modifier.fillMaxWidth().height(240.dp)) {
                DiagramWeb(source, thumb = true, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().clickable(onClickLabel = "Open the diagram larger", onClick = onOpen))
            }
            TextButton(onClick = onOpen, modifier = Modifier.padding(start = 4.dp)) { Text("Open larger") }
        }
    }
}

/** A diagram on the whole screen: pinch or use the buttons to zoom, drag to move. */
@Composable
fun DiagramScreen(source: String) {
    DiagramWeb(source, thumb = false, modifier = Modifier.fillMaxSize())
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun DiagramWeb(source: String, thumb: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val template = remember { context.assets.open("diagram.html").bufferedReader().use { it.readText() } }
    val html = remember(source, dark, thumb) { Diagrams.page(template, source, dark, thumb) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.setSupportZoom(false)
                setBackgroundColor(Color.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                webViewClient = WebViewClient()
            }
        },
        update = { w ->
            if (w.tag != html) {
                w.tag = html
                w.loadDataWithBaseURL("https://mindmill.local/", html, "text/html", "utf-8", null)
            }
        },
    )
}
