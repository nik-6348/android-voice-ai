package com.nik.voiceassistant.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EncryptedFileVaultTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `stagedFileFor preserves exact target filename for EncryptedFile AAD matching`() {
        val dir = tmp.newFolder("call_recordings")
        val target = File(dir, "call_1798359891580_629c878d.wav.enc")
        val (stagingDir, staged) = EncryptedFileVault.stagedFileFor(target, token = "ab12cd34")

        // Critical invariant: Jetpack EncryptedFile binds File.getName() as StreamingAead AAD.
        // The staged file must have the exact same basename as the final target file.
        assertEquals(target.name, staged.name)
        assertNotEquals(target.parentFile, staged.parentFile)
        assertEquals(target.parentFile, stagingDir.parentFile)
        assertEquals(stagingDir, staged.parentFile)
    }

    @Test
    fun `replaceTargetAtomically replaces existing file cleanly and removes staged source`() {
        val dir = tmp.newFolder("vault")
        val target = File(dir, "summary.json.enc")
        target.writeText("old-ciphertext")

        val (stagingDir, staged) = EncryptedFileVault.stagedFileFor(target, token = "11223344")
        assertTrue(stagingDir.mkdirs())
        val expectedBytes = byteArrayOf(1, 2, 3, 4, 5, 42, 99)
        staged.writeBytes(expectedBytes)

        val replaced = EncryptedFileVault.replaceTargetAtomically(staged, target)
        assertTrue(replaced)
        assertTrue(target.exists())
        assertArrayEquals(expectedBytes, target.readBytes())
        assertFalse(staged.exists())
    }

    @Test
    fun `replaceTargetAtomically returns false when staged file missing and leaves target intact`() {
        val dir = tmp.newFolder("vault_missing")
        val target = File(dir, "memory.json.enc")
        target.writeText("keep-me")

        val (stagingDir, staged) = EncryptedFileVault.stagedFileFor(target, token = "deadbeef")
        assertTrue(stagingDir.mkdirs())

        assertFalse(EncryptedFileVault.replaceTargetAtomically(staged, target))
        assertEquals("keep-me", target.readText())
    }
}
