package tedwester.convo.core.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AtomicFilesTest {

    @Test
    fun writeReplacesTargetAndLeavesNoTempFile() {
        val dir = tempDir()
        val target = File(dir, "index.json")
        target.writeText("""[{"id":"old"}]""")

        AtomicFiles.writeText(target, """[{"id":"new"}]""")

        assertEquals("""[{"id":"new"}]""", target.readText())
        assertTrue(dir.listFiles().orEmpty().none { it.name.contains(".tmp") })
    }

    @Test
    fun failedWriteDoesNotCreateTheTarget() {
        val dir = tempDir()
        val notADirectory = File(dir, "not-a-dir")
        notADirectory.writeText("x")
        val blocked = File(notADirectory, "chat.json")

        val failed = runCatching { AtomicFiles.writeText(blocked, "new") }

        assertTrue(failed.isFailure)
        assertFalse(blocked.exists())
        assertEquals("x", notADirectory.readText())
    }

    private fun tempDir(): File =
        File(System.getProperty("java.io.tmpdir"), "convo-atomic-${System.nanoTime()}")
            .also { it.mkdirs() }
}
