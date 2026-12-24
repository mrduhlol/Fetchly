package com.fetchly.app.domain.vault

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PrivateVaultManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun ensureNoMediaCreatesDirectoryAndSentinelFile() {
        val vaultDir = File(tempFolder.root, ".fetchly_vault")
        val manager = PrivateVaultManager(vaultDir, InMemoryVaultPinStorage())

        assertFalse(manager.hasNoMedia())
        val sentinel = manager.ensureNoMedia()

        assertTrue(vaultDir.isDirectory)
        assertTrue(sentinel.exists())
        assertEquals(PrivateVaultManager.NO_MEDIA_FILENAME, sentinel.name)
        assertTrue(manager.hasNoMedia())
    }

    @Test
    fun resolveVaultFileSanitizesPathTraversal() {
        val vaultDir = File(tempFolder.root, "vault")
        val manager = PrivateVaultManager(vaultDir, InMemoryVaultPinStorage())

        val resolved = manager.resolveVaultFile("../../escape/secret.mp4")

        assertEquals(vaultDir.canonicalPath, resolved.parentFile?.canonicalPath)
        assertEquals("secret.mp4", resolved.name)
        assertTrue(manager.hasNoMedia())
    }

    @Test
    fun listVaultFilesExcludesNoMedia() {
        val vaultDir = File(tempFolder.root, "vault")
        val manager = PrivateVaultManager(vaultDir, InMemoryVaultPinStorage())
        manager.ensureNoMedia()
        val video = manager.resolveVaultFile("clip.mp4")
        video.writeText("dummy")

        val files = manager.listVaultFiles()

        assertEquals(1, files.size)
        assertEquals("clip.mp4", files.first().name)
    }

    @Test
    fun pinLifecycleSetLockUnlockAndWrongPin() = runTest {
        val vaultDir = File(tempFolder.root, "vault")
        val manager = PrivateVaultManager(vaultDir, InMemoryVaultPinStorage())

        assertFalse(manager.setPin("12")) // too short
        assertFalse(manager.setPin("abcd")) // non-digits
        assertTrue(manager.setPin("4829"))

        assertFalse(manager.lockState.value.isLocked)
        assertTrue(manager.lockState.value.hasPinConfigured)

        manager.lock()
        assertTrue(manager.lockState.value.isLocked)

        assertFalse(manager.unlockWithPin("0000"))
        assertTrue(manager.lockState.value.isLocked)
        assertEquals(1, manager.lockState.value.failedAttempts)

        assertTrue(manager.unlockWithPin("4829"))
        assertFalse(manager.lockState.value.isLocked)
        assertEquals(0, manager.lockState.value.failedAttempts)
    }

    @Test
    fun biometricUnlockAndClearPin() = runTest {
        val vaultDir = File(tempFolder.root, "vault")
        val manager = PrivateVaultManager(vaultDir, InMemoryVaultPinStorage())

        manager.setPin("1357")
        manager.setBiometricEnabled(true)
        manager.lock()
        assertTrue(manager.lockState.value.isLocked)

        manager.unlockWithBiometric()
        assertFalse(manager.lockState.value.isLocked)

        manager.clearPin()
        assertFalse(manager.lockState.value.hasPinConfigured)
    }
}
