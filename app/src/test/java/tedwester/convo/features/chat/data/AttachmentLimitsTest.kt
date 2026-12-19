package tedwester.convo.features.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentLimitsTest {

    @Test
    fun imageAndVideoLimitsDifferFromDocuments() {
        assertEquals(AttachmentLimits.MAX_IMAGE_BYTES, AttachmentLimits.maxBytes("image/jpeg", "a.jpg"))
        assertEquals(AttachmentLimits.MAX_VIDEO_BYTES, AttachmentLimits.maxBytes("video/mp4", "clip.mp4"))
        assertEquals(AttachmentLimits.MAX_OTHER_BYTES, AttachmentLimits.maxBytes("application/pdf", "notes.pdf"))
        assertTrue(AttachmentLimits.MAX_IMAGE_BYTES > AttachmentLimits.MAX_OTHER_BYTES)
        assertTrue(AttachmentLimits.tooLargeMessage(10L * 1024 * 1024).contains("10 MB"))
    }
}
