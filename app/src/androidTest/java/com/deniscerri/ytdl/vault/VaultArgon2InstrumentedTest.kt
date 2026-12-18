package com.deniscerri.ytdl.vault

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deniscerri.ytdl.vault.crypto.VaultArgon2
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device instrumentation verification for native `libvault_argon2.so` (RFC 9106 Argon2id).
 */
@RunWith(AndroidJUnit4::class)
class VaultArgon2InstrumentedTest {

    @Test
    fun nativeArgon2id_deterministicAndSecretSensitive() {
        assertTrue("libvault_argon2.so must load on supported ABI", VaultArgon2.isAvailable)
        val salt = ByteArray(16) { (it + 1).toByte() }
        val secretA = ByteArray(32) { 0x5A }
        val secretB = ByteArray(32) { 0xA5.toByte() }

        val k1 = VaultArgon2.deriveKey("Pass#1234".toCharArray(), salt, secret = null, iterations = 2, memoryKiB = 8192, parallelism = 1)
        val k2 = VaultArgon2.deriveKey("Pass#1234".toCharArray(), salt, secret = null, iterations = 2, memoryKiB = 8192, parallelism = 1)
        val k4 = VaultArgon2.deriveKey("Pass#1234".toCharArray(), salt, secret = null, iterations = 2, memoryKiB = 8192, parallelism = 4)
        val kSecA = VaultArgon2.deriveKey("Pass#1234".toCharArray(), salt, secret = secretA, iterations = 2, memoryKiB = 8192, parallelism = 4)
        val kSecB = VaultArgon2.deriveKey("Pass#1234".toCharArray(), salt, secret = secretB, iterations = 2, memoryKiB = 8192, parallelism = 4)

        assertEquals(32, k1.size)
        assertArrayEquals(k1, k2)
        assertFalse(k1.contentEquals(k4))
        assertFalse(k4.contentEquals(kSecA))
        assertFalse(kSecA.contentEquals(kSecB))
    }

    @Test(expected = IllegalStateException::class)
    fun nativeArgon2id_rejectsShortSalt() {
        assertTrue(VaultArgon2.isAvailable)
        VaultArgon2.deriveKey("Pass#1234".toCharArray(), ByteArray(4), secret = null, iterations = 1, memoryKiB = 1024, parallelism = 1)
    }
}
