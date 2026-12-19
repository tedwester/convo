package tedwester.convo.features.chat.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.InputStream
import java.util.UUID
import tedwester.convo.features.chat.model.ChatAttachment

sealed class AttachmentIngest {
    data class Ready(val attachment: ChatAttachment) : AttachmentIngest()
    data class TooLarge(val limitBytes: Long) : AttachmentIngest()
    data object Failed : AttachmentIngest()
}

object AttachmentStore {
    fun ingest(context: Context, uri: Uri): AttachmentIngest {
        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri)
            ?: guessMimeFromName(queryDisplayName(context, uri))
        val displayName = queryDisplayName(context, uri)
            ?: defaultName(mimeType)
        val limit = AttachmentLimits.maxBytes(mimeType, displayName)
        val knownSize = querySize(context, uri)
        if (knownSize != null && knownSize > limit) {
            return AttachmentIngest.TooLarge(limit)
        }
        val ext = extensionFor(displayName, mimeType)
        val dir = File(context.filesDir, "attachments").also { it.mkdirs() }
        val id = UUID.randomUUID().toString()
        val dest = File(dir, "$id.$ext")
        return runCatching {
            val input = resolver.openInputStream(uri) ?: return AttachmentIngest.Failed
            input.use { stream ->
                when (copyCapped(stream, dest, limit)) {
                    CopyOutcome.TooLarge -> {
                        dest.delete()
                        AttachmentIngest.TooLarge(limit)
                    }
                    CopyOutcome.Failed -> {
                        dest.delete()
                        AttachmentIngest.Failed
                    }
                    CopyOutcome.Copied -> AttachmentIngest.Ready(
                        ChatAttachment(
                            id = id,
                            path = dest.absolutePath,
                            mimeType = mimeType,
                            displayName = displayName,
                        ),
                    )
                }
            }
        }.getOrElse {
            dest.delete()
            AttachmentIngest.Failed
        }
    }

    fun ingestFile(
        context: Context,
        file: File,
        mimeType: String? = null,
        displayName: String? = null,
        deleteSource: Boolean = false,
    ): AttachmentIngest {
        if (!file.exists() || !file.isFile) return AttachmentIngest.Failed
        val resolvedMime = mimeType ?: guessMimeFromName(file.name) ?: "application/octet-stream"
        val resolvedName = displayName ?: file.name
        val limit = AttachmentLimits.maxBytes(resolvedMime, resolvedName)
        if (file.length() > limit) {
            if (deleteSource) file.delete()
            return AttachmentIngest.TooLarge(limit)
        }
        val ext = extensionFor(resolvedName, resolvedMime)
        val dir = File(context.filesDir, "attachments").also { it.mkdirs() }
        val id = UUID.randomUUID().toString()
        val dest = File(dir, "$id.$ext")
        return runCatching {
            file.inputStream().use { input ->
                when (copyCapped(input, dest, limit)) {
                    CopyOutcome.TooLarge -> {
                        dest.delete()
                        if (deleteSource) file.delete()
                        AttachmentIngest.TooLarge(limit)
                    }
                    CopyOutcome.Failed -> {
                        dest.delete()
                        if (deleteSource) file.delete()
                        AttachmentIngest.Failed
                    }
                    CopyOutcome.Copied -> {
                        if (deleteSource) file.delete()
                        AttachmentIngest.Ready(
                            ChatAttachment(
                                id = id,
                                path = dest.absolutePath,
                                mimeType = resolvedMime,
                                displayName = resolvedName,
                            ),
                        )
                    }
                }
            }
        }.getOrElse {
            dest.delete()
            if (deleteSource) file.delete()
            AttachmentIngest.Failed
        }
    }

    fun ingestBytes(
        context: Context,
        bytes: ByteArray,
        mimeType: String,
        displayName: String,
    ): ChatAttachment? {
        if (bytes.isEmpty()) return null
        if (bytes.size.toLong() > AttachmentLimits.MAX_GENERATED_BYTES) return null
        val ext = extensionFor(displayName, mimeType)
        val dir = File(context.filesDir, "attachments").also { it.mkdirs() }
        val id = UUID.randomUUID().toString()
        val dest = File(dir, "$id.$ext")
        return runCatching {
            dest.outputStream().use { it.write(bytes) }
            ChatAttachment(
                id = id,
                path = dest.absolutePath,
                mimeType = mimeType,
                displayName = displayName,
            )
        }.getOrNull()
    }

    fun createCameraTempFile(context: Context): File {
        val dir = File(context.cacheDir, "camera").also { it.mkdirs() }
        return File(dir, "capture_${System.currentTimeMillis()}.jpg")
    }

    private fun copyCapped(input: InputStream, dest: File, limit: Long): CopyOutcome {
        var written = 0L
        dest.outputStream().use { output ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                written += read
                if (written > limit) return CopyOutcome.TooLarge
                output.write(buffer, 0, read)
            }
        }
        return if (written == 0L) CopyOutcome.Failed else CopyOutcome.Copied
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        val cursor = context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        ) ?: return uri.lastPathSegment
        return cursor.use {
            if (!it.moveToFirst()) return@use uri.lastPathSegment
            val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx < 0) uri.lastPathSegment else it.getString(idx)
        }
    }

    private fun querySize(context: Context, uri: Uri): Long? {
        val cursor = context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null,
        ) ?: return null
        return cursor.use {
            if (!it.moveToFirst()) return@use null
            val idx = it.getColumnIndex(OpenableColumns.SIZE)
            if (idx < 0 || it.isNull(idx)) null else it.getLong(idx).takeIf { size -> size >= 0L }
        }
    }

    private fun defaultName(mimeType: String?): String =
        when {
            mimeType?.startsWith("image/") == true -> "image.jpg"
            mimeType?.startsWith("video/") == true -> "video.mp4"
            else -> "file"
        }

    private fun extensionFor(displayName: String, mimeType: String?): String {
        val fromName = displayName.substringAfterLast('.', missingDelimiterValue = "")
        if (fromName.isNotBlank() && fromName.length <= 8) return fromName
        val fromMime = mimeType
            ?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        return fromMime?.takeIf { it.isNotBlank() } ?: "bin"
    }

    private fun guessMimeFromName(name: String?): String? {
        val ext = name?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotBlank() }
            ?: return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    }

    private enum class CopyOutcome { Copied, TooLarge, Failed }
}
