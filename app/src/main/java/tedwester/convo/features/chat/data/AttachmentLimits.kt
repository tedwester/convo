package tedwester.convo.features.chat.data

object AttachmentLimits {
    const val MAX_IMAGE_BYTES = 12L * 1024 * 1024
    const val MAX_VIDEO_BYTES = 20L * 1024 * 1024
    const val MAX_OTHER_BYTES = 10L * 1024 * 1024

    /** Generated replies can be larger than a user pick, but still bounded. */
    const val MAX_GENERATED_BYTES = 40L * 1024 * 1024

    /** Longest side kept when an image is recompressed for the API. */
    const val MAX_IMAGE_EDGE_PX = 2048

    /** Images at or under this size are sent as stored, when the edge fits. */
    const val IMAGE_ENCODE_AS_STORED_BYTES = 1_500_000L

    fun maxBytes(mimeType: String?, displayName: String): Long = when {
        isImage(mimeType, displayName) -> MAX_IMAGE_BYTES
        isVideo(mimeType, displayName) -> MAX_VIDEO_BYTES
        else -> MAX_OTHER_BYTES
    }

    fun tooLargeMessage(limitBytes: Long): String {
        val mb = limitBytes / (1024 * 1024)
        return "That file is too large. The limit is $mb MB."
    }

    private fun isImage(mimeType: String?, displayName: String): Boolean {
        if (mimeType?.startsWith("image/", ignoreCase = true) == true) return true
        return extension(displayName) in IMAGE_EXTENSIONS
    }

    private fun isVideo(mimeType: String?, displayName: String): Boolean {
        if (mimeType?.startsWith("video/", ignoreCase = true) == true) return true
        return extension(displayName) in VIDEO_EXTENSIONS
    }

    private fun extension(name: String): String =
        name.substringAfterLast('.', "").lowercase()

    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif",
    )
    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "webm", "mov", "m4v", "mkv",
    )
}
