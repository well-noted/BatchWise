package io.github.wellnoted.batchwise.data

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import io.github.wellnoted.batchwise.ui.ChatMarkdown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChatMarkdownTest {
    private fun styled(text: String) = ChatMarkdown.render(text).let { a -> a.text to a.spanStyles.map { a.text.substring(it.start, it.end) to it.item } }

    @Test
    fun boldItalicAndCode() {
        val (text, spans) = styled("I can't reliably match *all* your recipes, **really**. Try `list_uncategorized`.")
        assertEquals("I can't reliably match all your recipes, really. Try list_uncategorized.", text)
        assertEquals(FontStyle.Italic, spans.single { it.first == "all" }.second.fontStyle)
        assertEquals(FontWeight.Bold, spans.single { it.first == "really" }.second.fontWeight)
        assertTrue(spans.any { it.first == "list_uncategorized" }, "code keeps its underscores")
    }

    @Test
    fun headingsAndBullets() {
        val (text, spans) = styled("## Done\n- 40 breakfasts\n* 12 snacks")
        assertEquals("Done\n•  40 breakfasts\n•  12 snacks", text)
        assertEquals(FontWeight.Bold, spans.single { it.first == "Done" }.second.fontWeight)
    }

    @Test
    fun unpairedMarkersStayLiteral() {
        assertEquals("2 * 3 = 6, snake_case_name and **unfinished" to emptyList(), styled("2 * 3 = 6, snake_case_name and **unfinished"))
    }
}
