package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentRowGroupingTest {
    private fun content(index: Int, part: UIMessagePart) = MessagePartBlock.ContentBlock(part, index)

    @Test
    fun `consecutive attachments merge into one row in order`() {
        val image = UIMessagePart.Image("file:///a.png")
        val video = UIMessagePart.Video("file:///b.mp4")
        val doc = UIMessagePart.Document("file:///c.pdf", "c.pdf")
        val blocks = listOf(content(0, image), content(1, video), content(2, doc))

        val rows = blocks.groupAttachmentRows()

        assertEquals(1, rows.size)
        val row = rows.single() as AttachmentRowItem.Row
        assertEquals(listOf(image, video, doc), row.parts)
    }

    @Test
    fun `text between attachments splits the rows`() {
        val image = UIMessagePart.Image("file:///a.png")
        val text = UIMessagePart.Text("hello")
        val image2 = UIMessagePart.Image("file:///b.png")
        val blocks = listOf(content(0, image), content(1, text), content(2, image2))

        val rows = blocks.groupAttachmentRows()

        assertEquals(3, rows.size)
        assertTrue(rows[0] is AttachmentRowItem.Row)
        assertTrue(rows[1] is AttachmentRowItem.Other)
        assertTrue(rows[2] is AttachmentRowItem.Row)
        assertEquals(listOf(image), (rows[0] as AttachmentRowItem.Row).parts)
        assertEquals(listOf(image2), (rows[2] as AttachmentRowItem.Row).parts)
    }

    @Test
    fun `non attachment blocks are passed through in order`() {
        val text = UIMessagePart.Text("hi")
        val blocks = listOf(content(0, text))

        val rows = blocks.groupAttachmentRows()

        assertEquals(1, rows.size)
        assertTrue(rows.single() is AttachmentRowItem.Other)
    }

    @Test
    fun `empty input yields no rows`() {
        assertTrue(emptyList<MessagePartBlock>().groupAttachmentRows().isEmpty())
    }
}
