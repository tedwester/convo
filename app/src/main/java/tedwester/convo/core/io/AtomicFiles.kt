package tedwester.convo.core.io

import java.io.File
import java.io.FileOutputStream

object AtomicFiles {
    /**
     * Replaces [target] only after the new bytes are on disk. A crash mid-write
     * leaves the previous file intact.
     */
    fun writeText(target: File, contents: String) {
        val parent = target.parentFile ?: error("No parent for ${target.path}")
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            error("Could not create ${parent.path}")
        }
        val tmp = File(parent, "${target.name}.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(contents.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                if (!tmp.delete()) {
                    tmp.deleteOnExit()
                }
            }
        } catch (error: Exception) {
            tmp.delete()
            throw error
        }
    }
}
