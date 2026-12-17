package com.mesamanager.native_app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class AssistantModelTest {

    private fun tempFile(bytes: ByteArray): File =
        File.createTempFile("model", ".gguf").apply { deleteOnExit(); writeBytes(bytes) }

    @Test
    fun `reads GGUF version from header`() {
        val header = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte(), 3, 0, 0, 0, 9, 9)
        assertEquals(3, AssistantModel.readGgufVersion(tempFile(header)))
    }

    @Test
    fun `rejects non GGUF files`() {
        assertNull(AssistantModel.readGgufVersion(tempFile("not a model".toByteArray())))
        assertNull(AssistantModel.readGgufVersion(tempFile(byteArrayOf(1, 2))))
        assertNull(AssistantModel.readGgufVersion(File("does-not-exist.gguf")))
    }

    @Test
    fun `valid model requires exact size`() {
        val header = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte(), 3, 0, 0, 0)
        assertFalse(AssistantModel.isValidModelFile(tempFile(header)))
    }

    @Test
    fun `formats size in MB`() {
        assertEquals("638 MB", AssistantModel.formatSize())
    }
}
