package com.deniscerri.ytdl.vault

import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.VideoPreferences
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultFileCipher
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import com.deniscerri.ytdl.vault.crypto.VaultIngestSeal
import com.deniscerri.ytdl.vault.crypto.VaultKeyfile
import com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto
import com.deniscerri.ytdl.vault.crypto.VaultWordlist
import com.deniscerri.ytdl.vault.ingest.VaultPendingDownloadStore
import com.deniscerri.ytdl.vault.playback.VaultStreamIndex
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import javax.crypto.AEADBadTagException

class VaultCryptoAndEnvelopeTest {
    private fun streamIndex(data: ByteArray) =
        VaultStreamIndex(data.size.toLong()) { offset, target, size ->
            data.copyInto(target, 0, offset.toInt(), offset.toInt() + size)
            size
        }.scan()

    @Test fun fragmentedMp4IndexUsesVideoClockAndSkipsPayload() {
        fun int(n: Int) = java.nio.ByteBuffer.allocate(4).putInt(n).array()
        fun box(type: String, data: ByteArray) = int(data.size + 8) + type.toByteArray() + data
        val track = box("tkhd", ByteArray(12) + int(1)) + box("mdia",
            box("mdhd", ByteArray(12) + int(90000)) + box("hdlr", ByteArray(8) + "vide".toByteArray()))
        val init = box("ftyp", "iso6".toByteArray()) + box("moov", box("trak", track))
        fun fragment(time: Int) = box("moof", box("traf",
            box("tfhd", int(0) + int(1)) + box("tfdt", int(1 shl 24) + int(0) + int(time)))) +
            box("mdat", ByteArray(2048))
        val first = fragment(0)
        val stream = init + first + fragment(450000)
        val index = streamIndex(stream)!!
        assertArrayEquals(longArrayOf(0, 5_000_000), index.timesUs)
        assertArrayEquals(longArrayOf(init.size.toLong(), (init.size + first.size).toLong()), index.positions)
        assertNull(streamIndex(stream.dropLast(1).toByteArray()))
        assertNull(streamIndex(init))
    }

    @Test fun streamedMatroskaHandlesUnknownSegmentSizeAndTruncatedInput() {
        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val init = hex("1a45dfa3801853806701ffffffffffffff")
        val first = hex("1f43b67583e78100")
        val stream = init + first + hex("1f43b67584e7821388")
        val index = streamIndex(stream)!!
        assertArrayEquals(longArrayOf(0, 5_000_000), index.timesUs)
        assertArrayEquals(longArrayOf(init.size.toLong(), (init.size + first.size).toLong()), index.positions)
        assertNull(streamIndex(stream.dropLast(1).toByteArray()))
        assertNull(streamIndex(init + byteArrayOf(0)))
        assertNull(VaultStreamIndex(100) { _, _, _ -> throw java.io.IOException("locked") }.scan())
    }

    @Test fun newCredentialsRequireTwentyCodePointsAndAllFourClasses() {
        fun accepted(password: String) = VaultPasswordPolicy.accepts(password.toCharArray())
        assertTrue(accepted("A" + "b".repeat(17) + "2!"))
        assertFalse(accepted("A" + "b".repeat(16) + "2!"))
        assertFalse(accepted("A" + "b".repeat(16) + "2🔒"))
        assertTrue(accepted("A" + "b".repeat(17) + "2🔒"))
        assertFalse(accepted("b".repeat(20) + "2!"))
        assertFalse(accepted("A".repeat(20) + "2!"))
        assertFalse(accepted("Aa".repeat(10) + "!"))
        assertFalse(accepted("Aa".repeat(10) + "2 "))
    }

    @Test fun recoveryWordsDistinguishUnknownWordsFromBadChecksum() {
        val valid = ("ABANDON,\n".repeat(11) + "about").toCharArray()
        val words = VaultKeyfile.tokenizeChars(valid)
        assertEquals(12, words.size)
        assertTrue(words.all { VaultKeyfile.isRecoveryWord(it, false) })
        assertTrue(VaultKeyfile.isValidBip39PhraseChars(valid))
        assertFalse(VaultKeyfile.isRecoveryWord("abandonx", false))
        assertFalse(VaultKeyfile.isValidBip39PhraseChars("abandon ".repeat(12).toCharArray()))
        assertFalse(VaultKeyfile.isValidBip39PhraseChars("abandon ".repeat(11).toCharArray()))
        assertFalse(VaultKeyfile.isValidBip39PhraseChars("abandon ".repeat(13).toCharArray()))
    }

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        VaultPendingDownloadStore.clearAll()
    }

    @Test
    fun vaultHeader_serializeVerifyAndTamperRejection() {
        val rootKey = VaultCryptoPrimitives.randomBytes(32)
        val fileSalt = VaultCryptoPrimitives.randomBytes(16)
        val baseNonce = VaultCryptoPrimitives.randomBytes(16)
        val payloadLength = 150_123L

        val bytes = VaultHeader.serializeWithMac(
            rootKey = rootKey,
            version = VaultHeader.VERSION_GCM_CHUNKS,
            fileSalt = fileSalt,
            baseNonce = baseNonce,
            payloadLength = payloadLength
        )
        assertEquals(VaultHeader.HEADER_SIZE, bytes.size)
        assertEquals("YTVLT2", String(bytes.copyOfRange(0, 6), Charsets.US_ASCII))

        val expectedLen = VaultHeader.expectedFileLength(
            VaultHeader.VERSION_GCM_CHUNKS,
            VaultHeader.DEFAULT_CHUNK_SIZE,
            payloadLength
        )
        val parsed = VaultHeader.parseAndVerify(bytes, expectedLen, rootKey)
        assertEquals(VaultHeader.VERSION_GCM_CHUNKS, parsed.version)
        assertEquals(payloadLength, parsed.payloadLength)
        assertArrayEquals(fileSalt, parsed.fileSalt)
        assertArrayEquals(baseNonce, parsed.baseNonce)

        // Wrong root key fails MAC verification
        val wrongKey = VaultCryptoPrimitives.randomBytes(32)
        assertThrows(SecurityException::class.java) {
            VaultHeader.parseAndVerify(bytes, expectedLen, wrongKey)
        }

        // Tampering payloadLength fails MAC verification
        val tampered = bytes.copyOf()
        tampered[45] = (tampered[45].toInt() xor 0x01).toByte()
        assertThrows(SecurityException::class.java) {
            VaultHeader.parseAndVerify(tampered, expectedLen, rootKey)
        }

        // Truncated/extended file length fails size check
        assertThrows(AEADBadTagException::class.java) {
            VaultHeader.parseAndVerify(bytes, expectedLen - 1L, rootKey)
        }
    }

    @Test
    fun vaultFileCipher_gcmChunks_multiChunkRoundTripAndTamperDetection() {
        val rootKey = VaultCryptoPrimitives.randomBytes(32)
        val uuid = "11111111-2222-4333-8444-555555555555"
        // 200_000 bytes -> spans 4 chunks (65_536 * 3 + 3_392)
        val plaintext = ByteArray(200_000) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val container = File(tempFolder.root, "$uuid.vault.bin")

        val header = VaultFileCipher.encryptStream(
            input = ByteArrayInputStream(plaintext),
            plaintextLength = plaintext.size.toLong(),
            outputFile = container,
            rootKey = rootKey,
            uuid = uuid,
            cipherVersion = VaultHeader.VERSION_GCM_CHUNKS
        )
        assertEquals(header.expectedFileLength(), container.length())
        VaultFileCipher.verifyFirstChunkAndHeader(container, rootKey, uuid)

        val out = ByteArrayOutputStream()
        VaultFileCipher.decryptToStream(container, rootKey, uuid, out)
        assertArrayEquals(plaintext, out.toByteArray())

        // Cross-UUID key/AAD mismatch must fail
        assertThrows(AEADBadTagException::class.java) {
            VaultFileCipher.decryptToStream(
                container,
                rootKey,
                "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                ByteArrayOutputStream()
            )
        }

        // Bit-flip inside chunk 2 (offset past header + 2 full GCM chunks) must fail tag check
        RandomAccessFile(container, "rw").use { raf ->
            val targetOffset = VaultHeader.HEADER_SIZE.toLong() +
                (VaultHeader.DEFAULT_CHUNK_SIZE + VaultCryptoPrimitives.GCM_TAG_BYTES) * 2L + 100L
            raf.seek(targetOffset)
            val b = raf.read()
            raf.seek(targetOffset)
            raf.write(b xor 0x5A)
        }
        assertThrows(AEADBadTagException::class.java) {
            VaultFileCipher.decryptToStream(container, rootKey, uuid, ByteArrayOutputStream())
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun vaultFileCipher_ctr_isRejected() {
        val rootKey = VaultCryptoPrimitives.randomBytes(32)
        val uuid = "99999999-8888-4777-8666-555555555555"
        val plaintext = ByteArray(1024) { idx -> (idx and 0xFF).toByte() }
        val container = File(tempFolder.root, "$uuid.vault.bin")

        assertThrows(IllegalArgumentException::class.java) {
            VaultFileCipher.encryptStream(
                input = ByteArrayInputStream(plaintext),
                plaintextLength = plaintext.size.toLong(),
                outputFile = container,
                rootKey = rootKey,
                uuid = uuid,
                cipherVersion = VaultHeader.VERSION_CTR
            )
        }
    }

    @Test
    fun vaultFileCipher_opaqueV5_zeroMagicPaddedMultiChunkRoundTripAndTamperDetection() {
        val rootKey = VaultCryptoPrimitives.randomBytes(32)
        val uuid = "55555555-6666-4777-8888-999999999999"
        val plaintext = ByteArray(200_000) { idx -> ((idx * 19 + 5) and 0xFF).toByte() }
        val container = File(tempFolder.root, "$uuid.video.enc")

        val header = VaultFileCipher.encryptStream(
            input = ByteArrayInputStream(plaintext),
            plaintextLength = plaintext.size.toLong(),
            outputFile = container,
            rootKey = rootKey,
            uuid = uuid,
            cipherVersion = VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5
        )
        assertEquals(VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5, header.version)
        assertEquals(header.expectedFileLength(), container.length())
        // V-05: Padded to 1 MiB boundary and zero plaintext "YTVLT2" ASCII magic in header
        assertEquals(0L, container.length() % VaultHeader.PADDING_BOUNDARY_BYTES)
        val rawHeader = ByteArray(VaultHeader.HEADER_SIZE)
        RandomAccessFile(container, "r").use { it.readFully(rawHeader) }
        assertFalse(String(rawHeader.copyOfRange(0, 6), Charsets.US_ASCII) == "YTVLT2")

        VaultFileCipher.verifyFirstChunkAndHeader(container, rootKey, uuid)
        val out = ByteArrayOutputStream()
        VaultFileCipher.decryptToStream(container, rootKey, uuid, out)
        assertArrayEquals(plaintext, out.toByteArray())

        // Cross-UUID key/AAD mismatch must fail
        assertThrows(AEADBadTagException::class.java) {
            VaultFileCipher.decryptToStream(
                container,
                rootKey,
                "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                ByteArrayOutputStream()
            )
        }

        // Bit-flip inside encrypted header must fail GCM authentication
        val badHeaderFile = File(tempFolder.root, "$uuid.badhdr.enc")
        container.copyTo(badHeaderFile, overwrite = true)
        RandomAccessFile(badHeaderFile, "rw").use { raf ->
            raf.seek(35L)
            val b = raf.read()
            raf.seek(35L)
            raf.write(b xor 0xFF)
        }
        assertThrows(SecurityException::class.java) {
            VaultHeader.readAndVerify(badHeaderFile, rootKey)
        }

        // Bit-flip inside chunk 1 must fail GCM chunk tag check
        RandomAccessFile(container, "rw").use { raf ->
            val targetOffset = VaultHeader.HEADER_SIZE.toLong() +
                (VaultHeader.DEFAULT_CHUNK_SIZE + VaultCryptoPrimitives.GCM_TAG_BYTES) + 64L
            raf.seek(targetOffset)
            val b = raf.read()
            raf.seek(targetOffset)
            raf.write(b xor 0x33)
        }
        assertThrows(AEADBadTagException::class.java) {
            VaultFileCipher.decryptToStream(container, rootKey, uuid, ByteArrayOutputStream())
        }
    }

    @Test
    fun vaultSidecarCrypto_aadBindsItemIdAndPurpose() {
        val rootKey = VaultCryptoPrimitives.randomBytes(32)
        val secret = "Secret Video Title".toByteArray(Charsets.UTF_8)

        val blob = VaultSidecarCrypto.encryptToBytes(
            rootKey = rootKey,
            itemId = "item-a",
            purpose = VaultSidecarCrypto.PURPOSE_META,
            plaintext = secret
        )
        val blobLonger = VaultSidecarCrypto.encryptToBytes(
            rootKey = rootKey,
            itemId = "item-a",
            purpose = VaultSidecarCrypto.PURPOSE_META,
            plaintext = ("Secret Video Title " + "x".repeat(500)).toByteArray(Charsets.UTF_8)
        )
        // V-07: Fixed-size padded sidecars hide exact metadata size
        assertEquals(VaultSidecarCrypto.TARGET_META_BYTES, blob.size)
        assertEquals(blob.size, blobLonger.size)
        val plain = VaultSidecarCrypto.decryptFromBytes(
            rootKey = rootKey,
            itemId = "item-a",
            purpose = VaultSidecarCrypto.PURPOSE_META,
            blob = blob
        )
        assertArrayEquals(secret, plain)

        // Swapping to item-b fails AAD check
        assertThrows(AEADBadTagException::class.java) {
            VaultSidecarCrypto.decryptFromBytes(
                rootKey = rootKey,
                itemId = "item-b",
                purpose = VaultSidecarCrypto.PURPOSE_META,
                blob = blob
            )
        }

        // Swapping purpose fails HKDF + AAD check
        assertThrows(AEADBadTagException::class.java) {
            VaultSidecarCrypto.decryptFromBytes(
                rootKey = rootKey,
                itemId = "item-a",
                purpose = VaultSidecarCrypto.PURPOSE_THUMB,
                blob = blob
            )
        }
    }

    @Test
    fun vaultIngestSeal_rsaOaepSealAndUnsealRoundTrip() {
        val kp = VaultIngestSeal.generateKeyPair()
        val itemSecret = VaultCryptoPrimitives.randomBytes(32)
        val sealed = VaultIngestSeal.sealSecret(kp.publicKeyDer, itemSecret)
        assertFalse(sealed.contentEquals(itemSecret))
        val unsealed = VaultIngestSeal.unsealSecret(kp.privateKeyDer, sealed)
        assertArrayEquals(itemSecret, unsealed)
    }

    @Test
    fun vaultEnvelopeEngine_fullLifecycle_unlockRewrapDecoyStealthBackoffAndWipe() {
        val iterations = 2_000
        val created = VaultEnvelopeEngine.createNew(
            passwordChars = "Master#1234".toCharArray(),
            iterations = iterations,
            useArgon2id = false
        )
        assertEquals(iterations, created.envelope.kdfIterations)
        // V-07: v3 envelope has 2 symmetric unlabeled slots and zero password hashes or decoyConfigured flag
        assertEquals(VaultEnvelope.CURRENT_VERSION, created.envelope.version)
        assertEquals(2, created.envelope.slots.size)
        val envJson = created.envelope.toJsonString()
        assertFalse(envJson.contains("decoyConfigured"))
        assertFalse(envJson.contains("masterPasswordHashB64"))
        assertFalse(envJson.contains("decoyPasswordHashB64"))

        // Unlock with correct password recovers exact DEK
        val unlock1 = VaultEnvelopeEngine.unlockWithPassword(
            envelope = created.envelope,
            passwordChars = "Master#1234".toCharArray(),
            nowMs = 1_000L
        )
        assertTrue(unlock1 is VaultEnvelopeEngine.UnlockOutcome.Success)
        val s1 = unlock1 as VaultEnvelopeEngine.UnlockOutcome.Success
        assertFalse(s1.isDecoy)
        assertEquals(created.primarySlotIndex, s1.matchedSlotIndex)
        assertArrayEquals(created.dek, s1.dek)

        // Private ingest RSA key decrypts cleanly with primary DEK, fails with random/decoy DEK
        val privKey = VaultEnvelopeEngine.decryptIngestPrivateKey(s1.updatedEnvelope, s1.dek)
        val sealed = VaultIngestSeal.sealSecret(
            VaultCryptoPrimitives.decodeBase64(s1.updatedEnvelope.ingestPublicKeyB64),
            "item-key-32bytes-0123456789abcd!".toByteArray(Charsets.UTF_8)
        )
        val recovered = VaultIngestSeal.unsealSecret(privKey, sealed)
        assertEquals("item-key-32bytes-0123456789abcd!", String(recovered, Charsets.UTF_8))

        // Change master password instantaneously via DEK re-wrap
        val rewrapped = VaultEnvelopeEngine.rewrapPrimaryPassword(
            envelope = s1.updatedEnvelope,
            currentDek = s1.dek,
            newPasswordChars = "Rotated#9999".toCharArray(),
            primarySlotIndex = s1.matchedSlotIndex,
            upgradeToArgon2 = false
        )
        assertTrue(
            VaultEnvelopeEngine.unlockWithPassword(rewrapped, "Master#1234".toCharArray(), 2_000L)
                is VaultEnvelopeEngine.UnlockOutcome.WrongPassword
        )
        val unlock2 = VaultEnvelopeEngine.unlockWithPassword(
            rewrapped,
            "Rotated#9999".toCharArray(),
            2_000L
        ) as VaultEnvelopeEngine.UnlockOutcome.Success
        assertArrayEquals(created.dek, unlock2.dek)

        // Set decoy password and confirm separate decoy DEK
        val withDecoy = VaultEnvelopeEngine.setDecoyPassword(
            envelope = rewrapped,
            decoyPasswordChars = "Decoy@0000".toCharArray(),
            primarySlotIndex = unlock2.matchedSlotIndex
        )
        val decoyUnlock = VaultEnvelopeEngine.unlockWithPassword(
            withDecoy,
            "Decoy@0000".toCharArray(),
            3_000L
        ) as VaultEnvelopeEngine.UnlockOutcome.Success
        assertTrue(decoyUnlock.isDecoy)
        assertFalse(decoyUnlock.dek.contentEquals(created.dek))

        // Slow Stealth PIN check (V-14) + indistinguishable chaff when disabled
        val withStealth = VaultEnvelopeEngine.withStealthTrigger(withDecoy, true, "*#9090#".toCharArray())
        assertTrue(VaultEnvelopeEngine.matchesStealthPin(withStealth, "*#9090#"))
        assertTrue(VaultEnvelopeEngine.matchesStealthPin(withStealth, "  *#9090#  "))
        assertFalse(VaultEnvelopeEngine.matchesStealthPin(withStealth, "*#0000#"))
        val stealthOff = VaultEnvelopeEngine.withStealthTrigger(withStealth, false, null)
        assertFalse(VaultEnvelopeEngine.matchesStealthPin(stealthOff, "*#9090#"))
        assertFalse(stealthOff.hasStealthPin())
        assertTrue(!stealthOff.stealthPinSaltB64.isNullOrBlank() && !stealthOff.stealthPinHmacB64.isNullOrBlank())

        // Exponential backoff starting at attempt 3 + monotonic clock immunity (V-11) + immediate auto-wipe when cooldown is OFF
        var env = withStealth.copy(autoWipeThreshold = 5, resetCooldownEnabled = false)
        val r1 = VaultEnvelopeEngine.unlockWithPassword(env, "bad".toCharArray(), 10_000L, nowElapsedMs = 10_000L, bootCount = 1)
            as VaultEnvelopeEngine.UnlockOutcome.WrongPassword
        assertEquals(0L, r1.backoffMs)
        assertFalse(r1.autoWiped)
        env = r1.updatedEnvelope

        val r2 = VaultEnvelopeEngine.unlockWithPassword(env, "bad".toCharArray(), 11_000L, nowElapsedMs = 11_000L, bootCount = 1)
            as VaultEnvelopeEngine.UnlockOutcome.WrongPassword
        assertEquals(0L, r2.backoffMs)
        env = r2.updatedEnvelope

        val r3 = VaultEnvelopeEngine.unlockWithPassword(env, "bad".toCharArray(), 12_000L, nowElapsedMs = 12_000L, bootCount = 1)
            as VaultEnvelopeEngine.UnlockOutcome.WrongPassword
        assertEquals(5_000L, r3.backoffMs)
        assertFalse(r3.autoWiped)
        env = r3.updatedEnvelope

        // Locked out during backoff window — even if OS wall clock jumps far forward (+1 hour),
        // monotonic elapsedRealtime still enforces the remaining lockout!
        val lockedWallJump = VaultEnvelopeEngine.unlockWithPassword(
            env,
            "Rotated#9999".toCharArray(),
            nowMs = 12_000L + 3_600_000L,
            nowElapsedMs = 12_500L,
            bootCount = 1
        )
        assertTrue(lockedWallJump is VaultEnvelopeEngine.UnlockOutcome.LockedOut)

        // Reboot + forward clock jump must ALSO stay locked until monotonic post-boot uptime elapses.
        val lockedRebootJump = VaultEnvelopeEngine.unlockWithPassword(
            env,
            "Rotated#9999".toCharArray(),
            nowMs = 12_000L + 3_600_000L,
            nowElapsedMs = 1_000L,
            bootCount = 2
        )
        assertTrue(lockedRebootJump is VaultEnvelopeEngine.UnlockOutcome.LockedOut)

        val r4 = VaultEnvelopeEngine.unlockWithPassword(env, "bad".toCharArray(), 18_000L, nowElapsedMs = 18_000L, bootCount = 1)
            as VaultEnvelopeEngine.UnlockOutcome.WrongPassword
        assertEquals(15_000L, r4.backoffMs)
        assertEquals(1, r4.remainingBeforeWipe)
        env = r4.updatedEnvelope

        val r5 = VaultEnvelopeEngine.unlockWithPassword(env, "bad".toCharArray(), 35_000L, nowElapsedMs = 35_000L, bootCount = 1)
        assertTrue(r5 is VaultEnvelopeEngine.UnlockOutcome.WrongPassword)
        assertTrue((r5 as VaultEnvelopeEngine.UnlockOutcome.WrongPassword).autoWiped)
    }

    @Test
    fun vaultKeyfile_bip39_128bit_generateRecoverAndChecksumValidation() {
        assertEquals(2048, VaultWordlist.WORDS_2048.size)
        assertEquals(2048, VaultWordlist.WORDS_2048.toSet().size)

        val generated = VaultKeyfile.generate()
        assertEquals(VaultKeyfile.KEYFILE_BYTES, generated.keyfileBytes.size)
        assertEquals(VaultKeyfile.KEYFILE_BYTES, generated.recoverySecretBytes.size)
        assertEquals(VaultKeyfile.RECOVERY_WORD_COUNT, generated.recoveryWords.size)
        // Domain separation: 2FA keyfile bytes MUST differ from Master Recovery secret bytes
        assertFalse(generated.keyfileBytes.contentEquals(generated.recoverySecretBytes))

        val recoveredFromString = VaultKeyfile.recoverFromPhrase(generated.recoveryPhrase)
        assertArrayEquals(generated.keyfileBytes, recoveredFromString)

        val phraseChars = generated.recoveryPhrase.toCharArray()
        val recoveredFromChars = VaultKeyfile.recoverFromPhraseChars(phraseChars)
        assertArrayEquals(generated.keyfileBytes, recoveredFromChars)

        val masterRecovered = VaultKeyfile.recoverMasterKeyFromPhraseChars(generated.recoveryPhrase.toCharArray())!!
        assertArrayEquals(generated.keyfileBytes, masterRecovered.keyfileBytes)
        assertArrayEquals(generated.recoverySecretBytes, masterRecovered.recoverySecretBytes)
        masterRecovered.wipe()

        // Mutating a word invalidates the 4-bit SHA-256 checksum or entropy
        val badWords = generated.recoveryWords.toMutableList()
        badWords[0] = if (badWords[0] == "abandon") "ability" else "abandon"
        val badRecovered = VaultKeyfile.recoverFromPhrase(badWords.joinToString(" "))
        if (badRecovered != null) {
            assertFalse(badRecovered.contentEquals(generated.keyfileBytes))
        }
        generated.wipe()
    }

    @Test
    fun vaultEnvelopeEngine_masterRecoveryPhrase_recoversDekAndRejectsKeyfileSubstitution() {
        val generated = VaultKeyfile.generate()
        try {
            val created = VaultEnvelopeEngine.createNew(
                passwordChars = "OrigPass#123".toCharArray(),
                iterations = 2_000,
                useArgon2id = false,
                keyfileBytes = generated.keyfileBytes.copyOf(),
                recoverySecretBytes = generated.recoverySecretBytes.copyOf(),
            )
            // JSON round-trip preserves recoverySlot
            val reloaded = VaultEnvelope.fromJsonString(created.envelope.toJsonString())

            // Stealing only .ytdlkey (keyfileBytes) MUST NOT unlock the Master Recovery slot!
            val keyfileAttack = VaultEnvelopeEngine.recoverPrimaryDekWithSecret(
                envelope = reloaded,
                recoverySecretBytes = generated.keyfileBytes,
                nowMs = 1_000L,
                nowElapsedMs = 1_000L,
                bootCount = 1,
            )
            assertTrue(keyfileAttack is VaultEnvelopeEngine.RecoveryOutcome.InvalidPhrase)

            // Valid 12-word recovery phrase recovers exact Primary DEK
            val parsed = VaultKeyfile.recoverMasterKeyFromPhrase(generated.recoveryPhrase)!!
            try {
                val recovered = VaultEnvelopeEngine.recoverPrimaryDekWithSecret(
                    envelope = reloaded,
                    recoverySecretBytes = parsed.recoverySecretBytes,
                    nowMs = 2_000L,
                    nowElapsedMs = 2_000L,
                    bootCount = 1,
                )
                assertTrue(recovered is VaultEnvelopeEngine.RecoveryOutcome.Success)
                val ok = recovered as VaultEnvelopeEngine.RecoveryOutcome.Success
                assertArrayEquals(created.dek, ok.dek)

                // Re-wrapping password after recovery preserves recoverySlot and unlocks with new password
                val resetEnv = VaultEnvelopeEngine.rewrapPrimaryPassword(
                    envelope = ok.updatedEnvelope,
                    currentDek = ok.dek,
                    newPasswordChars = "FreshPass#999".toCharArray(),
                    primarySlotIndex = created.primarySlotIndex,
                    keyfileBytes = parsed.keyfileBytes,
                    upgradeToArgon2 = false,
                )
                val unlocked = VaultEnvelopeEngine.unlockWithPassword(
                    envelope = resetEnv,
                    passwordChars = "FreshPass#999".toCharArray(),
                    nowMs = 3_000L,
                    keyfileBytes = generated.keyfileBytes,
                ) as VaultEnvelopeEngine.UnlockOutcome.Success
                assertArrayEquals(created.dek, unlocked.dek)
                assertFalse(unlocked.isDecoy)

                // Recovery phrase continues to work after password rotation
                val recoveredAgain = VaultEnvelopeEngine.recoverPrimaryDekWithSecret(
                    envelope = resetEnv,
                    recoverySecretBytes = parsed.recoverySecretBytes,
                    nowMs = 4_000L,
                )
                assertTrue(recoveredAgain is VaultEnvelopeEngine.RecoveryOutcome.Success)
            } finally {
                parsed.wipe()
            }
        } finally {
            generated.wipe()
        }
    }

    @Test
    fun vaultEnvelopeAndSettings_preserveBiometricInvalidatedAndPasswordManagerFlags() {
        val iterations = 2_000
        val created = VaultEnvelopeEngine.createNew(
            passwordChars = "TestPass#123".toCharArray(),
            iterations = iterations,
            useArgon2id = false
        )
        assertFalse(created.envelope.biometricInvalidated)
        assertFalse(created.envelope.passwordManagerEnabled)

        val updatedEnv = created.envelope.copy(
            biometricEnabled = false,
            biometricInvalidated = true,
            passwordManagerEnabled = true
        )
        val unlocked = VaultEnvelopeEngine.unlockWithPassword(
            envelope = updatedEnv,
            passwordChars = "TestPass#123".toCharArray(),
            nowMs = 1_000L
        ) as VaultEnvelopeEngine.UnlockOutcome.Success
        assertTrue(unlocked.updatedEnvelope.biometricInvalidated)
        assertTrue(unlocked.updatedEnvelope.passwordManagerEnabled)

        val rewrapped = VaultEnvelopeEngine.rewrapPrimaryPassword(
            envelope = unlocked.updatedEnvelope,
            currentDek = unlocked.dek,
            newPasswordChars = "NewPass#456".toCharArray(),
            primarySlotIndex = unlocked.matchedSlotIndex,
            upgradeToArgon2 = false
        )
        assertTrue(rewrapped.passwordManagerEnabled)
        assertTrue(rewrapped.biometricInvalidated)

        val defaultSettings = VaultSettings()
        assertFalse(defaultSettings.passwordManagerEnabled)
        assertEquals(VaultSettings.DEFAULT_CONCURRENT_DOWNLOADS, defaultSettings.concurrentDownloads)
        assertEquals(VaultSettings.DEFAULT_CONCURRENT_FRAGMENTS, defaultSettings.concurrentFragments)
        val tuned = defaultSettings.copy(
            passwordManagerEnabled = true,
            concurrentDownloads = 3,
            concurrentFragments = 8,
            decoyConfigured = true,
        )
        val rt = VaultSettings.fromJsonString(tuned.toJsonString())
        assertTrue(rt.passwordManagerEnabled)
        assertEquals(3, rt.concurrentDownloads)
        assertEquals(8, rt.concurrentFragments)
        assertTrue(rt.decoyConfigured)
    }

    @Test
    fun vaultEnvelopeEngine_defaultIterationsAreStrong() {
        assertEquals(600_000, VaultCryptoPrimitives.PBKDF2_DEFAULT_ITERATIONS)
    }

    @Test
    fun vaultPendingDownloadStore_redactsSensitiveFieldsAndHydratesInRam() {
        val original = DownloadItem(
            id = 42L,
            url = "https://example.com/private-secret-video",
            title = "Sensitive Personal Video Title",
            author = "Secret Channel",
            thumb = "https://example.com/secret-thumb.jpg",
            duration = "04:20",
            type = DownloadType.video,
            format = Format(format_id = "18", container = "mp4"),
            container = "mp4",
            downloadSections = "",
            allFormats = mutableListOf(),
            downloadPath = "/storage/emulated/0/Download",
            website = "youtube",
            downloadSize = "12 MB",
            playlistTitle = "Secret Playlist",
            audioPreferences = AudioPreferences(),
            videoPreferences = VideoPreferences(),
            extraCommands = "--cookies /tmp/secret",
            customFileNameTemplate = "%(title)s",
            SaveThumb = true,
            status = "Queued",
            downloadStartTime = 123456L,
            logID = 99L,
            playlistURL = "https://example.com/playlist?list=secret",
            incognito = false,
            vaultMode = true,
            vaultJobUuid = ""
        )

        val (redacted, jobUuid) = VaultPendingDownloadStore.registerAndRedact(original)
        assertTrue(jobUuid.isNotBlank())
        assertEquals("vault://pending/$jobUuid", redacted.url)
        assertEquals("", redacted.title)
        assertEquals("", redacted.author)
        assertEquals("", redacted.thumb)
        assertEquals("", redacted.playlistTitle)
        assertNull(redacted.playlistURL)
        assertEquals("", redacted.extraCommands)
        assertEquals("", redacted.downloadPath)
        assertFalse(redacted.SaveThumb)
        assertTrue(redacted.incognito)
        assertTrue(redacted.vaultMode)
        assertTrue(VaultPendingDownloadStore.hasAny())

        val jobTemp = File(tempFolder.root, jobUuid)
        val hydrated = VaultPendingDownloadStore.hydrateForWorker(redacted, jobTemp)!!
        assertEquals(original.url, hydrated.url)
        assertEquals(original.title, hydrated.title)
        assertEquals(original.author, hydrated.author)
        assertEquals(original.thumb, hydrated.thumb)
        assertEquals(original.playlistURL, hydrated.playlistURL)
        assertEquals(original.extraCommands, hydrated.extraCommands)
        assertEquals(jobTemp.absolutePath, hydrated.downloadPath)
        assertEquals(jobUuid, hydrated.customFileNameTemplate)

        val consumed = VaultPendingDownloadStore.consume(jobUuid)!!
        assertEquals(original.url, consumed.realUrl)
        assertEquals(original.downloadPath, consumed.originalDownloadPath)
        assertFalse(VaultPendingDownloadStore.hasAny())
        assertNull(VaultPendingDownloadStore.hydrateForWorker(redacted, jobTemp))
    }

    @Test
    fun vaultItemMeta_provenanceSerialization_andLegacyFallback() {
        val meta = VaultItemMeta(
            id = "uuid-123",
            title = "Sample Clip",
            originalFileName = "Sample Clip.mp4",
            durationMs = 42_000L,
            filesizeBytes = 1_234_567L,
            width = 1920,
            height = 1080,
            mimeType = "video/mp4",
            dateAddedMs = 1_700_000_000_000L,
            sourceUrl = "https://example.com/watch?v=1",
            originalFilePath = "/storage/emulated/0/Download/YTDLnis/Video/Sample Clip.mp4",
            originalDir = "/storage/emulated/0/Download/YTDLnis/Video",
            fromDownloadHistory = true,
            author = "Creator",
            website = "youtube",
            thumbUrl = "https://img.example.com/1.jpg",
            durationText = "0:42",
            formatJson = "{\"ext\":\"mp4\"}",
            historyTimeSec = 1_700_000_000L,
            downloadId = 77L
        )
        val roundTrip = VaultItemMeta.fromJsonString(meta.toJsonString())
        assertEquals(meta, roundTrip)

        val legacyJson = """{"id":"legacy-1","title":"Old Clip","originalFileName":"old.mp4","durationMs":1000,"filesizeBytes":500,"width":640,"height":360,"mimeType":"video/mp4","dateAddedMs":1000}"""
        val legacy = VaultItemMeta.fromJsonString(legacyJson)
        assertEquals("legacy-1", legacy.id)
        assertEquals("", legacy.originalFilePath)
        assertEquals("", legacy.originalDir)
        assertFalse(legacy.fromDownloadHistory)
    }

    @Test
    fun phase1_newVaultDefaultsAutoWipeOff_preservesExistingAndLegacySettings() {
        val created = VaultEnvelopeEngine.createNew(
            passwordChars = "Master#1234".toCharArray(),
            iterations = 2_000,
            useArgon2id = false,
        )
        assertEquals(0, created.envelope.autoWipeThreshold)
        assertTrue(created.envelope.resetCooldownEnabled)
        assertEquals(0, VaultSettings().autoWipeThreshold)

        // Existing user preference (e.g. 5 or 10) is preserved across JSON serialization
        val explicitEnv = VaultEnvelope.fromJsonString(created.envelope.copy(autoWipeThreshold = 5).toJsonString())
        assertEquals(5, explicitEnv.autoWipeThreshold)
        val explicitSettings = VaultSettings.fromJsonString(VaultSettings(autoWipeThreshold = 20).toJsonString())
        assertEquals(20, explicitSettings.autoWipeThreshold)

        // Legacy blobs omitting `autoWipeThreshold` preserve legacy default (10)
        val legacySettings = VaultSettings.fromJsonString("""{"stealthMode":false}""")
        assertEquals(VaultSettings.LEGACY_DEFAULT_AUTO_WIPE_THRESHOLD, legacySettings.autoWipeThreshold)
    }

    @Test
    fun phase1_c01_autoWipeRespects24hCooldown_andIsDistinctFromManualReset() {
        val generated = VaultKeyfile.generate()
        try {
            val created = VaultEnvelopeEngine.createNew(
                passwordChars = "Primary#1234".toCharArray(),
                iterations = 2_000,
                useArgon2id = false,
                recoverySecretBytes = generated.recoverySecretBytes.copyOf(),
                autoWipeThreshold = 5,
            )
            var env = VaultEnvelopeEngine.setDecoyPassword(
                envelope = created.envelope,
                decoyPasswordChars = "Decoy#5678".toCharArray(),
                primarySlotIndex = created.primarySlotIndex,
            )
            assertTrue(env.resetCooldownEnabled)
            assertEquals(5, env.autoWipeThreshold)

            // Drive 5 failed attempts with backoff honored
            var t = 10_000L
            for (attempt in 1..4) {
                val res = VaultEnvelopeEngine.unlockWithPassword(
                    envelope = env,
                    passwordChars = "wrong".toCharArray(),
                    nowMs = t,
                    nowElapsedMs = t,
                    bootCount = 1,
                ) as VaultEnvelopeEngine.UnlockOutcome.WrongPassword
                assertFalse(res.autoWiped)
                assertFalse(res.pendingAutoWipeScheduled)
                env = res.updatedEnvelope
                t += res.backoffMs + 2_000L
            }

            // Attempt 5 reaches threshold WITH 24h cooldown ON -> MUST schedule pending auto-wipe, NOT wipe immediately
            val fifth = VaultEnvelopeEngine.unlockWithPassword(
                envelope = env,
                passwordChars = "wrong".toCharArray(),
                nowMs = t,
                nowElapsedMs = t,
                bootCount = 1,
            ) as VaultEnvelopeEngine.UnlockOutcome.WrongPassword
            assertFalse("Auto-wipe must not bypass 24h cooldown", fifth.autoWiped)
            assertTrue(fifth.pendingAutoWipeScheduled)
            assertEquals(VaultEnvelopeEngine.AUTO_WIPE_COOLDOWN_MS, fifth.pendingAutoWipeRemainingMs)
            env = fifth.updatedEnvelope
            assertTrue(env.hasPendingAutoWipe())
            assertEquals("Manual pendingResetAtMs must remain distinct (0)", 0L, env.pendingResetAtMs)

            // JSON round-trip preserves pendingAutoWipe*
            env = VaultEnvelope.fromJsonString(env.toJsonString())
            assertTrue(env.hasPendingAutoWipe())

            // Another wrong password after backoff (still within 24h) must NOT accelerate wipe
            t += fifth.backoffMs + 2_000L
            val sixth = VaultEnvelopeEngine.unlockWithPassword(
                envelope = env,
                passwordChars = "still-wrong".toCharArray(),
                nowMs = t,
                nowElapsedMs = t,
                bootCount = 1,
            ) as VaultEnvelopeEngine.UnlockOutcome.WrongPassword
            assertFalse(sixth.autoWiped)
            assertTrue(sixth.pendingAutoWipeScheduled)
            env = sixth.updatedEnvelope

            // Decoy authentication during pending auto-wipe MUST preserve Primary's pendingAutoWipe state
            t += sixth.backoffMs + 2_000L
            val decoyRes = VaultEnvelopeEngine.unlockWithPassword(
                envelope = env,
                passwordChars = "Decoy#5678".toCharArray(),
                nowMs = t,
                nowElapsedMs = t,
                bootCount = 1,
            ) as VaultEnvelopeEngine.UnlockOutcome.Success
            assertTrue(decoyRes.isDecoy)
            assertTrue(decoyRes.updatedEnvelope.hasPendingAutoWipe())
            assertEquals(env.failedAttempts, decoyRes.updatedEnvelope.failedAttempts)

            // Primary authentication cancels pending auto-wipe and resets attempts
            val primaryRes = VaultEnvelopeEngine.unlockWithPassword(
                envelope = env,
                passwordChars = "Primary#1234".toCharArray(),
                nowMs = t,
                nowElapsedMs = t,
                bootCount = 1,
            ) as VaultEnvelopeEngine.UnlockOutcome.Success
            assertFalse(primaryRes.isDecoy)
            assertFalse(primaryRes.updatedEnvelope.hasPendingAutoWipe())
            assertEquals(0, primaryRes.updatedEnvelope.failedAttempts)

            // Valid 12-word recovery phrase ALSO cancels pending auto-wipe
            val parsed = VaultKeyfile.recoverMasterKeyFromPhrase(generated.recoveryPhrase)!!
            try {
                val recOk = VaultEnvelopeEngine.recoverPrimaryDekWithSecret(
                    envelope = env,
                    recoverySecretBytes = parsed.recoverySecretBytes,
                    nowMs = t,
                    nowElapsedMs = t,
                    bootCount = 1,
                ) as VaultEnvelopeEngine.RecoveryOutcome.Success
                assertFalse(recOk.updatedEnvelope.hasPendingAutoWipe())
                assertEquals(0, recOk.updatedEnvelope.failedAttempts)
            } finally {
                parsed.wipe()
            }

            // Once 24h elapses without Primary cancelling, pending auto-wipe executes
            val after24h = env.pendingAutoWipeAtMs + 1_000L
            val after24hElapsed = env.pendingAutoWipeUntilElapsedMs + 1_000L
            assertTrue(env.isPendingAutoWipeElapsed(after24h, after24hElapsed, currentBootCount = 1))
            val expiredAttempt = VaultEnvelopeEngine.unlockWithPassword(
                envelope = env,
                passwordChars = "Primary#1234".toCharArray(),
                nowMs = after24h,
                nowElapsedMs = after24hElapsed,
                bootCount = 1,
            ) as VaultEnvelopeEngine.UnlockOutcome.WrongPassword
            assertTrue(expiredAttempt.autoWiped)
        } finally {
            generated.wipe()
        }
    }

    @Test
    fun phase1_m04_wipeDirectoriesAndVerify_cleansIsolatedDirs() {
        val vaultDir = File(tempFolder.root, "isolated_vault").apply { mkdirs() }
        val itemsDir = File(vaultDir, "items").apply { mkdirs() }
        File(vaultDir, "vault_envelope.bin").writeBytes(ByteArray(4096) { 0x42 })
        File(itemsDir, "test.meta.enc").writeBytes(ByteArray(4096) { 0x11 })
        val tmpDir = File(tempFolder.root, "isolated_vault_tmp").apply { mkdirs() }
        File(tmpDir, "temp.part").writeBytes(ByteArray(1024) { 0x22 })

        val result = VaultStorage.wipeDirectoriesAndVerify(vaultDir, tmpDir)
        assertTrue("Expected clean wipe, got errors=${result.errors} remaining=${result.remainingPaths}", result.allClean)
        assertFalse(vaultDir.exists())
        assertFalse(tmpDir.exists())
    }

    @Test
    fun opaqueEnvelopeFitsCombinedSecurityState() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        val created = VaultEnvelopeEngine.createNew("primary".toCharArray(), iterations = 2000, useArgon2id = false,
            recoverySecretBytes = ByteArray(32))
        val env = VaultEnvelopeEngine.setDecoyPassword(created.envelope, "decoy".toCharArray(), created.primarySlotIndex)
            .copy(biometricEnabled = true, biometricWrappedDekIvB64 = "a".repeat(16),
                biometricWrappedDekCtB64 = "b".repeat(64), pendingResetAtMs = Long.MAX_VALUE,
                pendingAutoWipeAtMs = Long.MAX_VALUE, stealthFailures = 8,
                stealthDelayStart = Long.MAX_VALUE, lockoutUntilElapsedMs = Long.MAX_VALUE)
        codec.testWrapKeyProvider = { ByteArray(32) { 1 } }
        try {
            val blob = codec.encodeOpaque(null, env)
            assertEquals(codec.FIXED_ENVELOPE_BYTES, blob.size)
            val roundTrip = requireNotNull(codec.decodeOpaque(null, blob))
            assertEquals(env.slots, roundTrip.slots)
            assertEquals(env.pendingAutoWipeAtMs, roundTrip.pendingAutoWipeAtMs)
            assertEquals(env.stealthFailures, roundTrip.stealthFailures)
        } finally {
            codec.testWrapKeyProvider = null
            created.dek.fill(0)
        }
    }

    @Test
    fun streamingV5RoundTripAndAbort() {
        val root = ByteArray(32) { it.toByte() }
        val id = java.util.UUID.randomUUID().toString()
        val output = File(tempFolder.root, "previous.enc")
        output.writeBytes(byteArrayOf(3, 2, 1))
        for (size in listOf(1, 65535, 65536, 65537, 1048633)) {
            val plain = ByteArray(size) { it.toByte() }
            val source = object : ByteArrayInputStream(plain) {
                override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(113, len))
            }
            val destination = File(tempFolder.root, "stream-$size.enc")
            val header = VaultFileCipher.encryptStream(source, -1L, destination, root, id)
            assertEquals(size.toLong(), header.payloadLength)
            val out = ByteArrayOutputStream()
            VaultFileCipher.decryptToStream(destination, root, id, out)
            assertArrayEquals(plain, out.toByteArray())
        }
        val previous = output.readBytes()
        for (cancel in listOf(false, true)) {
            assertThrows(java.io.IOException::class.java) {
                VaultFileCipher.encryptStream(ByteArrayInputStream(ByteArray(0)), -1L, output, root, id,
                    isCancelled = { cancel })
            }
            assertArrayEquals(previous, output.readBytes())
        }
    }

    @Test
    fun checkpointPreservesElapsedCooldownAcrossBoots() {
        val env = VaultEnvelopeEngine.createNew("test".toCharArray(), iterations = 2000, useArgon2id = false).envelope
            .copy(pendingAutoWipeAtMs = 11000L, pendingAutoWipeScheduledAtMs = 1000L,
                pendingAutoWipeUntilElapsedMs = 11000L, pendingAutoWipeBootCount = 1, stealthFailures = 6)
        val refreshed = VaultEnvelope.fromJsonString(env.checkpointWipes(9000, 9000, 1).toJsonString())
        assertEquals(6, refreshed.stealthFailures)
        assertEquals(1500L, refreshed.remainingAutoWipeCooldownMs(999999, 500, 2))
    }

    @Test
    fun rotateDecoyPreservesBothKeys() {
        val c = VaultEnvelopeEngine.createNew("primary".toCharArray(), iterations = 2000, useArgon2id = false)
        val initial = VaultEnvelopeEngine.setDecoyPassword(c.envelope, "old1".toCharArray(), c.primarySlotIndex)
        fun open(env: VaultEnvelope, password: String) =
            VaultEnvelopeEngine.unlockWithPassword(env, password.toCharArray(), nowMs = 10000L)
        val old = open(initial, "old1") as VaultEnvelopeEngine.UnlockOutcome.Success
        val changed = VaultEnvelopeEngine.rewrapDecoyPassword(initial, old.dek, "new2".toCharArray(), old.matchedSlotIndex)
        assertTrue(open(changed, "old1") is VaultEnvelopeEngine.UnlockOutcome.WrongPassword)
        assertTrue(old.dek.contentEquals((open(changed, "new2") as VaultEnvelopeEngine.UnlockOutcome.Success).dek))
        assertTrue(c.dek.contentEquals((open(changed, "primary") as VaultEnvelopeEngine.UnlockOutcome.Success).dek))
    }

    @Test
    fun staleCleanupMarkerCannotTargetReplacement() {
        val marker = tempFolder.newFile("cleanup")
        marker.writeText("original")
        assertTrue(VaultStorage.markerMatches(marker, "original"))
        assertFalse(VaultStorage.markerMatches(marker, "replacement"))
    }

    @Test
    fun runtimeManagerResolvesDownloadedSslCertWithoutParentFileBug() {
        val baseDir = tempFolder.newFolder("ytdlnis")
        val downloadedPython = File(baseDir, "downloaded_packages/python")
        val downloadedCert = File(downloadedPython, "usr/etc/tls/cert.pem").apply {
            parentFile!!.mkdirs()
            writeText("CERT")
        }
        val bundledPython = File(baseDir, "packages/python")
        val bundledCert = File(bundledPython, "usr/etc/tls/cert.pem").apply {
            parentFile!!.mkdirs()
            writeText("BUNDLED")
        }

        // Downloaded python cert must resolve inside downloaded_packages/python/usr/etc/tls/cert.pem
        val resolved = com.deniscerri.ytdl.core.RuntimeManager.resolveSslCertFile(
            baseDir = baseDir,
            ldDirs = listOf(downloadedPython, File(baseDir, "downloaded_packages/ffmpeg"))
        )
        assertEquals(downloadedCert.absolutePath, resolved)

        // When downloaded cert is absent, fall back cleanly to bundled cert.pem
        assertTrue(downloadedCert.delete())
        val fallback = com.deniscerri.ytdl.core.RuntimeManager.resolveSslCertFile(
            baseDir = baseDir,
            ldDirs = listOf(downloadedPython)
        )
        assertEquals(bundledCert.absolutePath, fallback)

        // OpenSSL conf resolves only when the file actually exists
        val nodeDir = File(baseDir, "downloaded_packages/node")
        assertEquals("", com.deniscerri.ytdl.core.RuntimeManager.resolveOpenSslConf(listOf(nodeDir)))
        val nodeConf = File(nodeDir, "usr/etc/tls/openssl.cnf").apply {
            parentFile!!.mkdirs()
            writeText("OPENSSL")
        }
        assertEquals(nodeConf.absolutePath, com.deniscerri.ytdl.core.RuntimeManager.resolveOpenSslConf(listOf(nodeDir)))
    }

    @Test
    fun vaultStderrClassifierMapsErrorsWithoutLeakingSecrets() {
        val secretUrl = "https://secret.example.invalid/token=PRIVATE_SECRET_12345"
        val tls = com.deniscerri.ytdl.core.RuntimeManager.classifyVaultStderrLine(
            "[tls @ 0x7341c7d000] error:0A000086:SSL routines::certificate verify failed $secretUrl"
        )
        assertEquals(1 to "TLS certificate verification failed while opening stream", tls)
        assertFalse(tls!!.second.contains("PRIVATE_SECRET_12345"))

        val forbidden = com.deniscerri.ytdl.core.RuntimeManager.classifyVaultStderrLine(
            "[https @ 0x1] HTTP error 403 Forbidden for $secretUrl"
        )
        assertEquals(2 to "Stream rejected by server (HTTP 403)", forbidden)

        val codec = com.deniscerri.ytdl.core.RuntimeManager.classifyVaultStderrLine(
            "[matroska @ 0x1] Error parsing AAC extradata, unable to determine samplerate."
        )
        assertEquals(3 to "Selected codecs are incompatible with the output container", codec)

        val net = com.deniscerri.ytdl.core.RuntimeManager.classifyVaultStderrLine(
            "[tcp @ 0x1] Failed to resolve hostname example.invalid: Connection timed out"
        )
        assertEquals(4 to "Network error while connecting to media stream", net)

        assertNull(com.deniscerri.ytdl.core.RuntimeManager.classifyVaultStderrLine("frame=25 fps=24.0"))
    }

    @Test
    fun h01_committedImportPreservesEncryptedBundleWhenCleanupThrowsOrVaultLocks() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 7).toByte() } }
        val dek = VaultCryptoPrimitives.randomBytes(32)
        val itemSeed = VaultCryptoPrimitives.randomBytes(32)
        try {
            val itemsDir = tempFolder.newFolder("h01_items")
            val cleanupDir = tempFolder.newFolder("h01_pending_cleanup")
            val sourceFile = tempFolder.newFile("secret_vacation_clip.mp4")
            val plaintext = ByteArray(150_000) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
            sourceFile.writeBytes(plaintext)

            val uuid = java.util.UUID.randomUUID().toString()
            val videoFile = VaultStorage.videoFile(itemsDir, uuid)
            val metaFile = VaultStorage.metaFile(itemsDir, uuid)
            val thumbFile = VaultStorage.thumbFile(itemsDir, uuid)
            val itemKeyFile = VaultStorage.itemKeyFile(itemsDir, uuid)

            // Build & verify committed encrypted bundle on isolated temp storage
            VaultFileCipher.encryptStream(
                ByteArrayInputStream(plaintext),
                VaultFileCipher.UNKNOWN_LENGTH,
                videoFile,
                itemSeed,
                uuid,
            )
            VaultSidecarCrypto.writeEncryptedFile(itemKeyFile, dek, uuid, VaultSidecarCrypto.PURPOSE_ITEM_KEY, itemSeed)
            VaultSidecarCrypto.writeEncryptedFile(
                metaFile,
                itemSeed,
                uuid,
                VaultSidecarCrypto.PURPOSE_META,
                VaultItemMeta(
                    id = uuid,
                    title = "Secret Vacation Clip",
                    originalFileName = "secret_vacation_clip.mp4",
                    durationMs = 10_000L,
                    filesizeBytes = plaintext.size.toLong(),
                    width = 1280,
                    height = 720,
                    mimeType = "video/mp4",
                    dateAddedMs = 1_700_000_000_000L,
                ).toJsonString().toByteArray(Charsets.UTF_8),
            )
            VaultStorage.writeChaffThumb(itemsDir, uuid)

            val token = com.deniscerri.ytdl.vault.ingest.VaultImporter.PendingTraceCleanup(
                uuid = uuid,
                filePath = sourceFile.absolutePath,
                contentUri = null,
                playbackMediaId = "local:${sourceFile.absolutePath}",
                historyId = 99L,
                fileLength = sourceFile.length(),
                fileLastModified = sourceFile.lastModified(),
                historyUrl = "https://private.example/secret-url",
                historyTitle = "Secret Vacation Clip",
            )

            // Unlock session, then trigger lock + cleanup exception immediately after source deletion.
            // Mirrors moveVideoToVault()'s commit boundary: once committed=true before deleteSource(),
            // neither cleanup exceptions nor lock-induced CancellationException may roll back the bundle.
            val gen = VaultSessionManager.generation()
            VaultSessionManager.unlockWithKey(dek.copyOf(), expectedGeneration = gen, decoy = false, slotIndex = 0)
            var cleanupAttempts = 0
            var outcomeFromInside: com.deniscerri.ytdl.vault.ingest.VaultImporter.MoveOutcome? = null
            var rolledBack = false
            runBlocking {
                val job = async {
                    val snap = VaultSessionManager.snapshotOrNull()!!
                    var committed = false
                    snap.use { s ->
                        try {
                            s.cancelOnLock()
                            committed = true
                            outcomeFromInside = com.deniscerri.ytdl.vault.ingest.VaultImporter.finalizeCommittedMove(
                                uuid = uuid,
                                resolvedTitle = "Secret Vacation Clip",
                                cleanupDir = cleanupDir,
                                cleanupToken = token,
                                deleteSource = {
                                    assertTrue(sourceFile.delete())
                                    // Immediately lock vault right after source deletion to trigger cancellation
                                    VaultSessionManager.lockAndZeroize()
                                    com.deniscerri.ytdl.vault.ingest.VaultImporter.SourceDeleteResult.Deleted
                                },
                                runCleanup = {
                                    cleanupAttempts++
                                    throw java.io.IOException("Simulated DB cleanup failure")
                                },
                            )
                        } catch (t: Throwable) {
                            if (!committed) {
                                rolledBack = true
                                VaultStorage.shredHeadAndDelete(videoFile)
                                VaultStorage.overwriteAndDelete(metaFile)
                                VaultStorage.overwriteAndDelete(thumbFile)
                                VaultStorage.overwriteAndDelete(itemKeyFile)
                            }
                            throw t
                        }
                    }
                }
                // Lock cancelled the outer async job; await() may propagate CancellationException.
                runCatching { job.await() }
            }

            assertFalse("Committed vault copy must NEVER be rolled back", rolledBack)
            assertTrue(outcomeFromInside is com.deniscerri.ytdl.vault.ingest.VaultImporter.MoveOutcome.MovedAndDeleted)
            assertEquals(1, cleanupAttempts)
            assertFalse("Original source was deleted", sourceFile.exists())

            // CRITICAL H-01 ASSERTION: Encrypted vault bundle MUST survive intact & fully decryptable!
            assertTrue(videoFile.exists())
            assertTrue(metaFile.exists())
            assertTrue(thumbFile.exists())
            assertTrue(itemKeyFile.exists())
            val recoveredSeed = VaultSidecarCrypto.readEncryptedFile(itemKeyFile, dek, uuid, VaultSidecarCrypto.PURPOSE_ITEM_KEY)
            assertArrayEquals(itemSeed, recoveredSeed)
            val decrypted = ByteArrayOutputStream()
            VaultFileCipher.decryptToStream(videoFile, recoveredSeed, uuid, decrypted)
            assertArrayEquals(plaintext, decrypted.toByteArray())
            recoveredSeed.fill(0)

            // Durable encrypted retry record must remain on disk with ZERO plaintext path/title leak
            val traceFile = File(cleanupDir, "$uuid.trace.enc")
            assertTrue(traceFile.exists())
            val rawBytes = traceFile.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(rawBytes.contains("secret_vacation_clip"))
            assertFalse(rawBytes.contains("Secret Vacation Clip"))
            assertFalse(rawBytes.contains("private.example"))

            // Startup retry decrypts the record, completes cleanup, and removes the record
            var retriedUuid: String? = null
            val completed = kotlinx.coroutines.runBlocking {
                com.deniscerri.ytdl.vault.ingest.VaultImporter.retryPendingTraceCleanupsInDir(
                    cleanupDir = cleanupDir,
                    isSourceStillPresent = { path, _ -> !path.isNullOrBlank() && File(path).exists() },
                    runCleanup = { rec ->
                        retriedUuid = rec.uuid
                        assertEquals(sourceFile.absolutePath, rec.filePath)
                        true
                    },
                )
            }
            assertEquals(1, completed)
            assertEquals(uuid, retriedUuid)
            assertFalse(traceFile.exists())
        } finally {
            VaultSessionManager.lockAndZeroize()
            codec.testWrapKeyProvider = null
            dek.fill(0)
            itemSeed.fill(0)
        }
    }

    @Test
    fun m01_sessionLeasesWipeIdleCopiesImmediatelyAndDeferInFlightSafely() {
        val dek = ByteArray(32) { (it + 11).toByte() }
        try {
            val gen0 = VaultSessionManager.generation()
            VaultSessionManager.unlockWithKey(dek.copyOf(), expectedGeneration = gen0, decoy = false, slotIndex = 0)

            val idleSnap = VaultSessionManager.snapshotOrNull()!!
            val busySnap = VaultSessionManager.snapshotOrNull()!!
            assertTrue(idleSnap.peekDekForTest().contentEquals(dek))
            assertTrue(busySnap.peekDekForTest().contentEquals(dek))

            // Hold an active lease on busySnap while locking the vault
            assertTrue(busySnap.tryAcquireLease())
            VaultSessionManager.lockAndZeroize()

            // Idle snapshot key copy MUST be wiped synchronously by lockAndZeroize()
            assertTrue("Idle snapshot DEK must be zeroed immediately on lock", idleSnap.peekDekForTest().all { it == 0.toByte() })
            assertFalse(idleSnap.isActive())
            assertFalse(busySnap.isActive())
            assertFalse("Revoked snapshot must reject new leases", busySnap.tryAcquireLease())

            // In-flight leased snapshot MUST stay intact until its active crypto step releases the lease
            assertTrue("In-flight leased DEK must not be corrupted mid-crypto", busySnap.peekDekForTest().contentEquals(dek))
            busySnap.releaseLease()
            assertTrue("Leased DEK must be wiped synchronously upon release after lock", busySnap.peekDekForTest().all { it == 0.toByte() })

            idleSnap.close()
            busySnap.close()
        } finally {
            VaultSessionManager.lockAndZeroize()
            dek.fill(0)
        }
    }

    @Test
    fun m02_atomicBitmapRegistrationRecyclesOnLockAndRejectsStaleGenerations() {
        val dek = ByteArray(32) { (it + 23).toByte() }
        try {
            val gen0 = VaultSessionManager.generation()
            VaultSessionManager.unlockWithKey(dek.copyOf(), expectedGeneration = gen0, decoy = false, slotIndex = 0)
            val activeGen = VaultSessionManager.generation()

            var activeRecycled = 0
            assertTrue(VaultSessionManager.registerBitmapHandleForTest(activeGen) { activeRecycled++ })
            assertEquals(0, activeRecycled)

            // Locking drains & recycles all registered graphics atomically under the same lock
            VaultSessionManager.lockAndZeroize()
            assertEquals(1, activeRecycled)

            // Late background decode arriving after lock is rejected and recycled immediately
            var lateAfterLockRecycled = 0
            assertFalse(VaultSessionManager.registerBitmapHandleForTest(activeGen) { lateAfterLockRecycled++ })
            assertEquals(1, lateAfterLockRecycled)

            // Even after a NEW session unlocks, a stale decode from the previous generation is rejected & recycled
            val genBeforeReunlock = VaultSessionManager.generation()
            VaultSessionManager.unlockWithKey(dek.copyOf(), expectedGeneration = genBeforeReunlock, decoy = false, slotIndex = 0)
            var staleGenRecycled = 0
            assertFalse(VaultSessionManager.registerBitmapHandleForTest(activeGen) { staleGenRecycled++ })
            assertEquals(1, staleGenRecycled)
        } finally {
            VaultSessionManager.lockAndZeroize()
            dek.fill(0)
        }
    }

    @Test
    fun m03_importTransactionRecoveryReclaimsIncompletePreservesCommittedAndIgnoresChaff() {
        val itemsDir = tempFolder.newFolder("m03_items")
        val incompleteUuid = java.util.UUID.randomUUID().toString()
        val committedUuid = java.util.UUID.randomUUID().toString()
        val activeUuid = java.util.UUID.randomUUID().toString()
        val chaffUuid = java.util.UUID.randomUUID().toString()

        try {
            // 1) Incomplete ingest (crashed after writing video.enc + meta.enc, BEFORE wrap.enc/itemkey.enc)
            VaultStorage.beginIngestTransaction(itemsDir, incompleteUuid)
            VaultStorage.markIngestInactive(incompleteUuid)
            VaultStorage.videoFile(itemsDir, incompleteUuid).writeBytes(ByteArray(VaultHeader.HEADER_SIZE + 512) { 0x11 })
            VaultStorage.metaFile(itemsDir, incompleteUuid).writeBytes(ByteArray(128) { 0x22 })
            val orphanWriting = File(itemsDir, "$incompleteUuid.video.enc.12345.writing").apply { writeBytes(ByteArray(256)) }
            val orphanTmp = File(itemsDir, "$incompleteUuid.meta.enc.99999.tmp").apply { writeBytes(ByteArray(64)) }

            // 2) Committed ingest where crash occurred right before deleting .ingest.tx (all 4 files exist!)
            VaultStorage.beginIngestTransaction(itemsDir, committedUuid)
            VaultStorage.markIngestInactive(committedUuid)
            val committedVideo = VaultStorage.videoFile(itemsDir, committedUuid).apply { writeBytes(ByteArray(VaultHeader.HEADER_SIZE + 512) { 0x33 }) }
            val committedMeta = VaultStorage.metaFile(itemsDir, committedUuid).apply { writeBytes(ByteArray(128) { 0x44 }) }
            val committedThumb = VaultStorage.thumbFile(itemsDir, committedUuid).apply { writeBytes(ByteArray(128) { 0x55 }) }
            val committedWrap = VaultStorage.wrappedKeyFile(itemsDir, committedUuid).apply { writeBytes(ByteArray(256) { 0x66 }) }

            // 3) Actively running in-process ingest (MUST be skipped!)
            VaultStorage.beginIngestTransaction(itemsDir, activeUuid)
            val activeWriting = File(itemsDir, "$activeUuid.video.enc.777.writing").apply { writeBytes(ByteArray(256)) }

            // 4) Unrelated chaff / legacy bundle without .ingest.tx (MUST NEVER be touched!)
            val chaffVideo = VaultStorage.videoFile(itemsDir, chaffUuid).apply { writeBytes(ByteArray(VaultHeader.HEADER_SIZE + 512) { 0x77 }) }
            val chaffMeta = VaultStorage.metaFile(itemsDir, chaffUuid).apply { writeBytes(ByteArray(128) { 0x88.toByte() }) }

            val summary = VaultStorage.recoverIncompleteIngestsInDir(itemsDir)
            assertEquals(1, summary.reclaimedIncompleteUuids)
            assertEquals(1, summary.preservedCommittedUuids)
            assertEquals(2, summary.sweptTempFiles)

            // Incomplete UUID and stale temps reclaimed
            assertFalse(VaultStorage.videoFile(itemsDir, incompleteUuid).exists())
            assertFalse(VaultStorage.metaFile(itemsDir, incompleteUuid).exists())
            assertFalse(VaultStorage.ingestTxFile(itemsDir, incompleteUuid).exists())
            assertFalse(orphanWriting.exists())
            assertFalse(orphanTmp.exists())

            // Committed UUID preserved 100% intact; only its leftover .ingest.tx removed
            assertTrue(committedVideo.exists())
            assertTrue(committedMeta.exists())
            assertTrue(committedThumb.exists())
            assertTrue(committedWrap.exists())
            assertFalse(VaultStorage.ingestTxFile(itemsDir, committedUuid).exists())

            // Active ingest and unrelated chaff/legacy items completely untouched
            assertTrue(VaultStorage.ingestTxFile(itemsDir, activeUuid).exists())
            assertTrue(activeWriting.exists())
            assertTrue(chaffVideo.exists())
            assertTrue(chaffMeta.exists())
        } finally {
            VaultStorage.markIngestInactive(activeUuid)
        }
    }

    @Test
    fun m04_exportReservesExclusivelyCleansFailedCopyAndRecoversInterruptedTempsSafely() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 31).toByte() } }
        val itemRoot = VaultCryptoPrimitives.randomBytes(32)
        try {
            val exportDir = tempFolder.newFolder("m04_export")
            val cleanupDir = tempFolder.newFolder("m04_cleanup")
            val itemsDir = tempFolder.newFolder("m04_items")

            // Pre-existing user file with the same name MUST NEVER be overwritten or deleted
            val bystander = File(exportDir, "vacation.mp4").apply { writeBytes("DO_NOT_DELETE".toByteArray()) }

            val uuid = java.util.UUID.randomUUID().toString()
            val plaintext = ByteArray(140_000) { idx -> ((idx * 13 + 9) and 0xFF).toByte() }
            val videoFile = VaultStorage.videoFile(itemsDir, uuid)
            VaultFileCipher.encryptStream(
                ByteArrayInputStream(plaintext),
                VaultFileCipher.UNKNOWN_LENGTH,
                videoFile,
                itemRoot,
                uuid,
            )

            // 1) Inject rename failure + partial copyTo failure -> BOTH tmpFile and reserved destFile cleaned,
            //    bystander "vacation.mp4" untouched!
            var failedDest: File? = null
            assertThrows(java.io.IOException::class.java) {
                VaultRepository.executeDirectExportToDir(
                    candidateDir = exportDir,
                    cleanupDir = cleanupDir,
                    videoFile = videoFile,
                    itemRoot = itemRoot,
                    uuid = uuid,
                    preferredName = "vacation.mp4",
                    isCancelled = { false },
                    onProgress = { _, _ -> },
                    renameImpl = { _, _ -> false },
                    copyFallbackImpl = { _, dst ->
                        failedDest = dst
                        dst.writeBytes(ByteArray(4096) { 0x55 }) // partial plaintext written
                        throw java.io.IOException("Simulated disk full mid-copy")
                    },
                )
            }
            assertTrue("Bystander file must remain intact", bystander.exists())
            assertEquals("DO_NOT_DELETE", bystander.readText())
            assertEquals("vacation (1).mp4", failedDest?.name)
            assertFalse("Partially copied reserved destination must be deleted on failure", failedDest!!.exists())
            assertEquals("No leftover .tmp_*.part files allowed", 0, exportDir.listFiles { _, n -> n.startsWith(".tmp_") }!!.size)
            assertEquals("Cleanup record cleared after clean failure rollback", 0, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)

            // 2) Normal export succeeds to exclusive "vacation (1).mp4", bystander stays intact, record cleared
            val published = VaultRepository.executeDirectExportToDir(
                candidateDir = exportDir,
                cleanupDir = cleanupDir,
                videoFile = videoFile,
                itemRoot = itemRoot,
                uuid = uuid,
                preferredName = "vacation.mp4",
                isCancelled = { false },
                onProgress = { _, _ -> },
            )
            assertEquals("vacation (1).mp4", published.name)
            assertArrayEquals(plaintext, published.readBytes())
            assertEquals("DO_NOT_DELETE", bystander.readText())
            assertEquals(0, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)

            // 3) Simulated process crash mid-export (both .tmp_*.part and reserved partial dest present)
            val crashedTmp = File(exportDir, ".tmp_deadbeef0102.part").apply { writeBytes(ByteArray(2048) { 0x21 }) }
            val crashedDest = File(exportDir, "secret_crashed_video.mp4").apply { writeBytes(ByteArray(512) { 0x22 }) }
            val txCrash = java.util.UUID.randomUUID().toString()
            val encRecord = VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(txCrash, crashedTmp.absolutePath, crashedDest.absolutePath),
            )
            // Verify zero plaintext filename leak inside encrypted export record
            assertFalse(encRecord.readBytes().toString(Charsets.ISO_8859_1).contains("secret_crashed_video"))

            // 4) Simulated crash AFTER atomic rename commit (tmp gone, dest matches expectedBytes) -> MUST preserve completed export!
            val postCommitDest = File(exportDir, "completed_export.mp4").apply { writeBytes(plaintext) }
            val txPostCommit = java.util.UUID.randomUUID().toString()
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(
                    txId = txPostCommit,
                    tmpPath = File(exportDir, ".tmp_already_renamed.part").absolutePath,
                    reservedDestPath = postCommitDest.absolutePath,
                    phase = VaultRepository.EXPORT_PHASE_WRITING,
                    expectedBytes = plaintext.size.toLong(),
                ),
            )

            val cleaned = VaultRepository.cleanupInterruptedExportTempsInDir(cleanupDir)
            assertEquals(2, cleaned)
            assertFalse(crashedTmp.exists())
            assertFalse(crashedDest.exists())
            assertTrue("Completed export must NEVER be deleted by startup cleanup", postCommitDest.exists())
            assertArrayEquals(plaintext, postCommitDest.readBytes())
            assertEquals(0, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)
        } finally {
            codec.testWrapKeyProvider = null
            itemRoot.fill(0)
        }
    }

    @Test
    fun m06_exportCrashBoundariesPreservePublishedAndCleanPartialWithoutRenamingPlaintext() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 41).toByte() } }
        val itemRoot = VaultCryptoPrimitives.randomBytes(32)
        try {
            val exportDir = tempFolder.newFolder("m06_export")
            val cleanupDir = tempFolder.newFolder("m06_cleanup")
            val itemsDir = tempFolder.newFolder("m06_items")
            val uuid = java.util.UUID.randomUUID().toString()
            val plaintext = ByteArray(100_000) { idx -> ((idx * 19 + 5) and 0xFF).toByte() }
            val videoFile = VaultStorage.videoFile(itemsDir, uuid)
            VaultFileCipher.encryptStream(
                ByteArrayInputStream(plaintext),
                VaultFileCipher.UNKNOWN_LENGTH,
                videoFile,
                itemRoot,
                uuid,
            )

            // 1) Simulated crash AFTER atomic renameTo succeeded, BEFORE clearing journal:
            //    journal stays in WRITING with tmpFile gone and destFile.length() == expectedBytes.
            //    Startup recovery MUST preserve the completed export and clear the journal!
            val renameCrashMarker = object : RuntimeException("Simulated kill after atomic rename") {}
            try {
                VaultRepository.executeDirectExportToDir(
                    candidateDir = exportDir,
                    cleanupDir = cleanupDir,
                    videoFile = videoFile,
                    itemRoot = itemRoot,
                    uuid = uuid,
                    preferredName = "atomic_rename_crash.mp4",
                    isCancelled = { false },
                    onProgress = { _, _ -> },
                    afterPublishBeforeJournalClear = { throw renameCrashMarker },
                )
                fail("Expected simulated crash")
            } catch (e: RuntimeException) {
                assertTrue(e === renameCrashMarker)
            }
            val atomicDest = File(exportDir, "atomic_rename_crash.mp4")
            assertTrue("Atomic rename export must exist before recovery", atomicDest.exists())
            assertEquals(1, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)
            assertEquals(1, VaultRepository.cleanupInterruptedExportTempsInDir(cleanupDir))
            assertTrue("Atomic rename export must survive crash before journal clear", atomicDest.exists())
            assertArrayEquals(plaintext, atomicDest.readBytes())
            assertEquals(0, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)

            // 2) Copy-fallback crash AFTER PUBLISHED persisted, BEFORE tmpFile deleted:
            //    must preserve destFile and delete leftover tmpFile!
            val copyCrashMarker = object : RuntimeException("Simulated kill after PUBLISHED before tmp delete") {}
            try {
                VaultRepository.executeDirectExportToDir(
                    candidateDir = exportDir,
                    cleanupDir = cleanupDir,
                    videoFile = videoFile,
                    itemRoot = itemRoot,
                    uuid = uuid,
                    preferredName = "copy_published_crash.mp4",
                    isCancelled = { false },
                    onProgress = { _, _ -> },
                    renameImpl = { _, _ -> false },
                    afterPublishBeforeJournalClear = { throw copyCrashMarker },
                )
                fail("Expected simulated crash after PUBLISHED")
            } catch (e: RuntimeException) {
                assertTrue(e === copyCrashMarker)
            }
            val copyPublishedDest = File(exportDir, "copy_published_crash.mp4")
            assertTrue("destFile already published before crash", copyPublishedDest.exists())
            assertEquals(1, exportDir.listFiles { _, n -> n.startsWith(".tmp_") }!!.size)
            assertEquals(1, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)

            assertEquals(1, VaultRepository.cleanupInterruptedExportTempsInDir(cleanupDir))
            assertTrue("PUBLISHED copy-fallback export must survive recovery", copyPublishedDest.exists())
            assertArrayEquals(plaintext, copyPublishedDest.readBytes())
            assertEquals("Leftover tmpFile must be deleted by recovery", 0, exportDir.listFiles { _, n -> n.startsWith(".tmp_") }!!.size)
            assertEquals(0, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)

            // 3) Failure during copyFallback -> crash BETWEEN deleting partial destFile and tmpFile:
            //    destFile is deleted FIRST, journal is ABORTING, recovery deletes leftover tmpFile.
            val catchCrashMarker = object : RuntimeException("Simulated kill between dest delete and tmp delete") {}
            var partialDestRef: File? = null
            try {
                VaultRepository.executeDirectExportToDir(
                    candidateDir = exportDir,
                    cleanupDir = cleanupDir,
                    videoFile = videoFile,
                    itemRoot = itemRoot,
                    uuid = uuid,
                    preferredName = "catch_interrupted.mp4",
                    isCancelled = { false },
                    onProgress = { _, _ -> },
                    renameImpl = { _, _ -> false },
                    copyFallbackImpl = { _, dst ->
                        partialDestRef = dst
                        dst.writeBytes(ByteArray(2048) { 0x42 })
                        throw java.io.IOException("ENOSPC mid-copy")
                    },
                    afterDestDeletedInCatch = {
                        assertFalse("destFile MUST be deleted BEFORE tmpFile", partialDestRef!!.exists())
                        assertEquals("tmpFile still exists at crash boundary", 1, exportDir.listFiles { _, n -> n.startsWith(".tmp_") }!!.size)
                        throw catchCrashMarker
                    },
                )
                fail("Expected simulated crash in catch")
            } catch (e: RuntimeException) {
                assertTrue(e === catchCrashMarker)
            }
            assertFalse(partialDestRef!!.exists())
            assertEquals(1, exportDir.listFiles { _, n -> n.startsWith(".tmp_") }!!.size)
            assertEquals(1, VaultRepository.cleanupInterruptedExportTempsInDir(cleanupDir))
            assertEquals(0, exportDir.listFiles { _, n -> n.startsWith(".tmp_") }!!.size)
            assertEquals(0, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)

            // 4) Partial destFile with missing tmpFile in ABORTING OR mismatched expectedBytes in WRITING
            //    must NEVER be mistaken for a completed export!
            val truncatedDest = File(exportDir, "truncated_partial.mp4").apply { writeBytes(ByteArray(4096) { 0x33 }) }
            val abortingDest = File(exportDir, "aborting_partial.mp4").apply { writeBytes(plaintext) }
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(
                    txId = java.util.UUID.randomUUID().toString(),
                    tmpPath = File(exportDir, ".tmp_gone1.part").absolutePath,
                    reservedDestPath = truncatedDest.absolutePath,
                    phase = VaultRepository.EXPORT_PHASE_WRITING,
                    expectedBytes = plaintext.size.toLong(),
                ),
            )
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(
                    txId = java.util.UUID.randomUUID().toString(),
                    tmpPath = File(exportDir, ".tmp_gone2.part").absolutePath,
                    reservedDestPath = abortingDest.absolutePath,
                    phase = VaultRepository.EXPORT_PHASE_ABORTING,
                    expectedBytes = plaintext.size.toLong(),
                ),
            )
            assertEquals(2, VaultRepository.cleanupInterruptedExportTempsInDir(cleanupDir))
            assertFalse("Truncated WRITING dest with missing tmp must be removed", truncatedDest.exists())
            assertFalse("ABORTING dest must always be removed", abortingDest.exists())

            // 5) In-place zeroing on .tmp_*.part deletes without creating any untracked sibling file
            val soloDir = tempFolder.newFolder("m06_inplace")
            val tmpPlain = File(soloDir, ".tmp_abc123.part").apply { writeBytes(ByteArray(16_384) { 0x7A }) }
            assertTrue(VaultStorage.overwriteAndDelete(tmpPlain, renameAfterZero = false))
            assertFalse(tmpPlain.exists())
            assertEquals(0, soloDir.listFiles()!!.size)
        } finally {
            codec.testWrapKeyProvider = null
            itemRoot.fill(0)
        }
    }

    @Test
    fun m05_mandatoryJournalsBlockPlaintextAndRecoverUriRecordsSafely() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 53).toByte() } }
        val itemRoot = VaultCryptoPrimitives.randomBytes(32)
        try {
            val exportDir = tempFolder.newFolder("m05_export")
            val cleanupDir = tempFolder.newFolder("m05_cleanup")
            val itemsDir = tempFolder.newFolder("m05_items")
            val uuid = java.util.UUID.randomUUID().toString()
            val plaintext = ByteArray(70_000) { idx -> ((idx * 7 + 11) and 0xFF).toByte() }
            val videoFile = VaultStorage.videoFile(itemsDir, uuid)
            VaultFileCipher.encryptStream(
                ByteArrayInputStream(plaintext),
                VaultFileCipher.UNKNOWN_LENGTH,
                videoFile,
                itemRoot,
                uuid,
            )

            // 1) Export journal persistence failure MUST fail closed BEFORE decrypting any plaintext
            var progressCalled = false
            assertThrows(VaultRepository.ExportJournalException::class.java) {
                VaultRepository.executeDirectExportToDir(
                    candidateDir = exportDir,
                    cleanupDir = cleanupDir,
                    videoFile = videoFile,
                    itemRoot = itemRoot,
                    uuid = uuid,
                    preferredName = "blocked_export.mp4",
                    isCancelled = { false },
                    onProgress = { _, _ -> progressCalled = true },
                    persistRecordImpl = { _, _ -> throw java.io.IOException("Simulated Keystore/disk journal failure") },
                )
            }
            assertFalse("No plaintext decryption may run when journal fails", progressCalled)
            assertEquals("No reserved dest or .tmp file left behind", 0, exportDir.listFiles()!!.size)

            // 2) Import trace-cleanup journal persistence failure MUST NOT delete original source
            val sourceFile = tempFolder.newFile("m05_keep_original.mp4").apply { writeBytes(plaintext) }
            var deleteCalled = false
            val token = com.deniscerri.ytdl.vault.ingest.VaultImporter.PendingTraceCleanup(
                uuid = uuid,
                filePath = sourceFile.absolutePath,
                contentUri = null,
                playbackMediaId = null,
                historyId = null,
                fileLength = sourceFile.length(),
                fileLastModified = sourceFile.lastModified(),
            )
            val outcome = runBlocking {
                com.deniscerri.ytdl.vault.ingest.VaultImporter.finalizeCommittedMove(
                    uuid = uuid,
                    resolvedTitle = "Keep Original",
                    cleanupDir = cleanupDir,
                    cleanupToken = token,
                    deleteSource = {
                        deleteCalled = true
                        com.deniscerri.ytdl.vault.ingest.VaultImporter.SourceDeleteResult.Deleted
                    },
                    runCleanup = { true },
                    persistRecordImpl = { _, _ -> throw java.io.IOException("Simulated trace journal failure") },
                )
            }
            assertFalse("Source deletion must NOT execute if trace journal fails", deleteCalled)
            assertTrue(sourceFile.exists())
            assertTrue(outcome is com.deniscerri.ytdl.vault.ingest.VaultImporter.MoveOutcome.ImportedNeedsManualDelete)

            // 3) Pre-OS-delete contentUri-only trace record: skipped & cleared if source still exists,
            //    scrubbed & cleared if source was already deleted by OS before crash.
            val cancelledUuid = java.util.UUID.randomUUID().toString()
            val approvedUuid = java.util.UUID.randomUUID().toString()
            com.deniscerri.ytdl.vault.ingest.VaultImporter.persistPendingTraceCleanup(
                cleanupDir,
                com.deniscerri.ytdl.vault.ingest.VaultImporter.SerializedTraceCleanup(
                    uuid = cancelledUuid,
                    filePath = null,
                    contentUriString = "content://media/external/video/media/101",
                    playbackMediaId = null,
                    historyId = 10L,
                    fileLength = -1L,
                    fileLastModified = -1L,
                    historyUrl = null,
                    historyThumbUrl = null,
                    historyTitle = null,
                ),
            )
            com.deniscerri.ytdl.vault.ingest.VaultImporter.persistPendingTraceCleanup(
                cleanupDir,
                com.deniscerri.ytdl.vault.ingest.VaultImporter.SerializedTraceCleanup(
                    uuid = approvedUuid,
                    filePath = null,
                    contentUriString = "content://media/external/video/media/102",
                    playbackMediaId = null,
                    historyId = 11L,
                    fileLength = -1L,
                    fileLastModified = -1L,
                    historyUrl = null,
                    historyThumbUrl = null,
                    historyTitle = null,
                ),
            )
            val scrubbedUuids = mutableListOf<String>()
            val retried = runBlocking {
                com.deniscerri.ytdl.vault.ingest.VaultImporter.retryPendingTraceCleanupsInDir(
                    cleanupDir = cleanupDir,
                    isSourceStillPresent = { _, uri -> uri == "content://media/external/video/media/101" },
                    runCleanup = { rec ->
                        scrubbedUuids.add(rec.uuid)
                        true
                    },
                )
            }
            assertEquals(1, retried)
            assertEquals(listOf(approvedUuid), scrubbedUuids)
            assertEquals(0, cleanupDir.listFiles { _, n -> n.endsWith(".trace.enc") }!!.size)

            // 4) SAF / MediaStore URI export recovery handles RETRY_LATER vs DELETED_OR_ABSENT vs PUBLISHED
            val retryTx = java.util.UUID.randomUUID().toString()
            val deletedTx = java.util.UUID.randomUUID().toString()
            val pubTx = java.util.UUID.randomUUID().toString()
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(txId = retryTx, contentUri = "content://saf/unmounted/1", phase = VaultRepository.EXPORT_PHASE_WRITING),
            )
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(txId = deletedTx, contentUri = "content://media/pending/2", phase = VaultRepository.EXPORT_PHASE_WRITING),
            )
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(txId = pubTx, contentUri = "content://saf/published/3", phase = VaultRepository.EXPORT_PHASE_PUBLISHED),
            )
            val uriDeleteCalls = mutableListOf<String>()
            val uriCleaned = VaultRepository.cleanupInterruptedExportTempsInDir(
                cleanupDir = cleanupDir,
                deleteUri = { uri ->
                    uriDeleteCalls.add(uri)
                    if (uri.contains("unmounted")) VaultRepository.UriCleanupOutcome.RETRY_LATER
                    else VaultRepository.UriCleanupOutcome.DELETED_OR_ABSENT
                },
            )
            assertEquals(2, uriCleaned) // deletedTx + pubTx cleared; retryTx kept for next mount
            assertFalse("PUBLISHED URI must never be deleted", uriDeleteCalls.contains("content://saf/published/3"))
            assertTrue(File(cleanupDir, "$retryTx.export.enc").exists())
            assertFalse(File(cleanupDir, "$deletedTx.export.enc").exists())
            assertFalse(File(cleanupDir, "$pubTx.export.enc").exists())
        } finally {
            codec.testWrapKeyProvider = null
            itemRoot.fill(0)
        }
    }

    @Test
    fun m01_authoritativeEnvelopeSurvivesMidPairLockAndRejectsWipeRace() {
        val dek = VaultCryptoPrimitives.randomBytes(32)
        try {
            val gen = VaultSessionManager.generation()
            VaultSessionManager.unlockWithKey(dek.copyOf(), expectedGeneration = gen, decoy = false, slotIndex = 0)
            val snap = VaultSessionManager.snapshotOrNull()!!
            val baseEnv = VaultEnvelope(
                ingestPublicKeyB64 = "AA==",
                ingestPrivateKeySaltB64 = "BB==",
                ingestPrivateKeyIvB64 = "CC==",
                ingestPrivateKeyCtB64 = "DD==",
                autoWipeThreshold = 10,
                resetCooldownEnabled = true,
                passwordManagerEnabled = false,
            )

            // 1) Vault locks immediately after authoritative envelope is written, before settings sidecar:
            //    both writes complete without split-brain, and leased DEK is wiped right after.
            val writeOrder = mutableListOf<String>()
            var writtenEnv: VaultEnvelope? = null
            var writtenSettings: VaultSettings? = null
            val desired = VaultSettings(
                autoWipeThreshold = 5,
                resetCooldownEnabled = false,
                passwordManagerEnabled = true,
                concurrentDownloads = 3,
            )
            snap.use { session ->
                VaultRepository.commitPrimarySettingsPair(
                    session = session,
                    startWipeGen = VaultStorage.wipeGeneration.get(),
                    hasPendingCleanup = { false },
                    loadEnvelope = { baseEnv },
                    transformEnvelope = { env ->
                        env.copy(
                            autoWipeThreshold = desired.autoWipeThreshold,
                            resetCooldownEnabled = desired.resetCooldownEnabled,
                            passwordManagerEnabled = desired.passwordManagerEnabled,
                            vaultConcurrentDownloads = desired.concurrentDownloads,
                        )
                    },
                    writeEnvelope = { env ->
                        writeOrder.add("envelope")
                        writtenEnv = env
                        // Simulate emergency/background lock arriving right between envelope and sidecar!
                        VaultSessionManager.lockAndZeroize()
                    },
                    writeSettings = { settings, leasedDek, _ ->
                        writeOrder.add("settings")
                        assertTrue("Leased DEK must remain valid until lease exits", leasedDek.contentEquals(dek))
                        writtenSettings = settings
                    },
                    newSettings = desired,
                )
            }
            assertEquals(listOf("envelope", "settings"), writeOrder)
            assertEquals(5, writtenEnv?.autoWipeThreshold)
            assertEquals(5, writtenSettings?.autoWipeThreshold)
            assertTrue("Leased snapshot DEK wiped immediately after lock + release", snap.peekDekForTest().all { it == 0.toByte() })

            // 2) Reconciling stale settings against authoritative envelope fixes policy drift (primary only)
            val staleSidecar = VaultSettings(autoWipeThreshold = 20, resetCooldownEnabled = true, passwordManagerEnabled = false)
            val reconciled = VaultRepository.reconcileSettingsWithEnvelope(staleSidecar, writtenEnv!!)
            assertEquals(5, reconciled.autoWipeThreshold)
            assertFalse(reconciled.resetCooldownEnabled)
            assertTrue(reconciled.passwordManagerEnabled)
            assertEquals(3, reconciled.concurrentDownloads)

            // 3) Wipe/replacement race during transformEnvelope MUST reject publication
            val gen2 = VaultSessionManager.generation()
            VaultSessionManager.unlockWithKey(dek.copyOf(), expectedGeneration = gen2, decoy = false, slotIndex = 0)
            val snap2 = VaultSessionManager.snapshotOrNull()!!
            var wroteAfterWipe = false
            snap2.use { session ->
                val startWipe = VaultStorage.wipeGeneration.get()
                assertThrows(SecurityException::class.java) {
                    VaultRepository.commitPrimarySettingsPair(
                        session = session,
                        startWipeGen = startWipe,
                        hasPendingCleanup = { false },
                        loadEnvelope = { baseEnv },
                        transformEnvelope = { env ->
                            VaultStorage.wipeGeneration.incrementAndGet()
                            env
                        },
                        writeEnvelope = { wroteAfterWipe = true },
                        writeSettings = { _, _, _ -> wroteAfterWipe = true },
                        newSettings = desired,
                    )
                }
            }
            assertFalse("Wipe race must block both envelope and settings writes", wroteAfterWipe)
        } finally {
            VaultSessionManager.lockAndZeroize()
            dek.fill(0)
        }
    }

    @Test
    fun m07_recoveryCoordinatesBarrierAndSkipsActiveExportsSidecarsAndForeignWritingFiles() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 61).toByte() } }
        val activeTx = java.util.UUID.randomUUID().toString()
        val crashedTx = java.util.UUID.randomUUID().toString()
        val activeSidecarTmpName = "${java.util.UUID.randomUUID()}.meta.enc.123456.tmp"
        try {
            val exportDir = tempFolder.newFolder("m07_export")
            val cleanupDir = tempFolder.newFolder("m07_cleanup")
            val itemsDir = tempFolder.newFolder("m07_items")

            // 1) Active export overlapping startup cleanup MUST NOT be touched
            val activeTmp = File(exportDir, ".tmp_live0001.part").apply { writeBytes(ByteArray(1024) { 0x11 }) }
            val activeDest = File(exportDir, "live_export.mp4").apply { createNewFile() }
            val activeWritingRec = File(cleanupDir, "$activeTx.export.enc.999.writing").apply { writeBytes(ByteArray(64)) }
            VaultRepository.activeExportTxIds.add(activeTx)
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(activeTx, activeTmp.absolutePath, activeDest.absolutePath),
            )

            // Crashed inactive export alongside it MUST be cleaned
            val crashedTmp = File(exportDir, ".tmp_dead0002.part").apply { writeBytes(ByteArray(1024) { 0x22 }) }
            val crashedDest = File(exportDir, "crashed_export.mp4").apply { createNewFile() }
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(crashedTx, crashedTmp.absolutePath, crashedDest.absolutePath),
            )

            // Trace-cleanup recovery MUST NOT touch `.export.enc.*.writing` files!
            runBlocking {
                com.deniscerri.ytdl.vault.ingest.VaultImporter.retryPendingTraceCleanupsInDir(
                    cleanupDir = cleanupDir,
                    isSourceStillPresent = { _, _ -> false },
                    runCleanup = { true },
                )
            }
            assertTrue("Trace cleanup must not delete export .writing temp", activeWritingRec.exists())

            // Export recovery cleans ONLY crashedTx, leaving activeTx files untouched
            val cleaned = VaultRepository.cleanupInterruptedExportTempsInDir(cleanupDir)
            assertEquals(1, cleaned)
            assertTrue(activeTmp.exists())
            assertTrue(activeDest.exists())
            assertTrue(activeWritingRec.exists())
            assertTrue(File(cleanupDir, "$activeTx.export.enc").exists())
            assertFalse(crashedTmp.exists())
            assertFalse(crashedDest.exists())
            assertFalse(File(cleanupDir, "$crashedTx.export.enc").exists())

            // 2) Active non-ingest sidecar writer (e.g. renameItem / backfillThumb) protected in itemsDir
            VaultStorage.markSidecarTempActive(activeSidecarTmpName)
            val liveSidecarTmp = File(itemsDir, activeSidecarTmpName).apply { writeBytes(ByteArray(128)) }
            val staleSidecarTmp = File(itemsDir, "${java.util.UUID.randomUUID()}.meta.enc.111.tmp").apply { writeBytes(ByteArray(128)) }
            val summary = VaultStorage.recoverIncompleteIngestsInDir(itemsDir)
            assertEquals(1, summary.sweptTempFiles)
            assertTrue("Active sidecar temp must survive ingest sweep", liveSidecarTmp.exists())
            assertFalse("Stale sidecar temp must be swept", staleSidecarTmp.exists())

            // 3) Async startup recovery barrier suspends concurrent caller until running job finishes
            VaultStorage.resetStartupRecoveryForTest(markSucceeded = false)
            val gateSignal = kotlinx.coroutines.CompletableDeferred<Unit>()
            var passedBarrier = false
            runBlocking {
                val runner = async {
                    VaultStorage.runStartupRecoveryInternal(
                        stages = listOf(
                            VaultStorage.RecoveryStage.INCOMPLETE_INGESTS to {
                                gateSignal.await()
                                0
                            },
                        ),
                    )
                }
                val waiter = async {
                    kotlinx.coroutines.delay(30L)
                    VaultStorage.runStartupRecoveryInternal(
                        stages = listOf(
                            VaultStorage.RecoveryStage.INCOMPLETE_INGESTS to {
                                fail("Must await running recovery job")
                                0
                            },
                        ),
                    )
                    passedBarrier = true
                }
                kotlinx.coroutines.delay(80L)
                assertFalse("Operation must wait on startup recovery barrier", passedBarrier)
                gateSignal.complete(Unit)
                runner.await()
                waiter.await()
            }
            assertTrue(passedBarrier)
        } finally {
            VaultRepository.activeExportTxIds.remove(activeTx)
            VaultStorage.markSidecarTempInactive(activeSidecarTmpName)
            VaultStorage.resetStartupRecoveryForTest(markSucceeded = true)
            codec.testWrapKeyProvider = null
        }
    }

    @Test
    fun m08_thumbnailAndTraceScrubberPropagateVerifiedDeletionResults() {
        val scrubRoot = tempFolder.newFolder("m08_scrub")
        val artDir = tempFolder.newFolder("m08_art")
        val infoDir = tempFolder.newFolder("m08_info")
        val picassoDir = tempFolder.newFolder("m08_picasso")

        val videoPath = File(tempFolder.root, "private_clip.mp4").absolutePath
        val length = 123456L
        val lastMod = 1700000000000L
        val md5 = java.security.MessageDigest.getInstance("MD5")
        val scrubHex = md5.digest("$videoPath|$length|$lastMod|480-kf".toByteArray())
            .joinToString("") { String.format(java.util.Locale.ROOT, "%02x", it) }
        val scrubBucket = File(scrubRoot, scrubHex).apply { mkdirs() }
        val scrubThumb = File(scrubBucket, "kf_001.jpg").apply { writeBytes(ByteArray(512) { 0x1A }) }

        val mediaId = "local:$videoPath"
        val safeArtName = mediaId.replace(Regex("[^a-zA-Z0-9._-]"), "_") + ".webp"
        val artThumb = File(artDir, safeArtName).apply { writeBytes(ByteArray(512) { 0x2B }) }

        val url = "https://example.com/watch?v=secret999"
        val crc = java.util.zip.CRC32().apply { update(url.toByteArray(Charsets.UTF_8)) }.value.toString(16)
        val infoFile = File(infoDir, "${crc}_video.info.json").apply { writeText("{\"title\":\"secret\"}") }

        val thumbUrl = "https://img.example.com/secret999.jpg"
        val picassoMeta = File(picassoDir, "abc123.0").apply { writeText("$thumbUrl\nGET\n") }
        val picassoBody = File(picassoDir, "abc123.1").apply { writeBytes(ByteArray(512) { 0x3C }) }

        // 1) Failing deletion MUST return false (never discard retry record while traces remain!)
        assertFalse(
            com.deniscerri.ytdl.vault.ingest.VaultImporter.shredScrubThumbsInDir(
                scrubRoot, videoPath, length, lastMod, deleteFileImpl = { false }
            )
        )
        assertFalse(
            com.deniscerri.ytdl.vault.ingest.VaultImporter.shredArtThumbsInDir(
                artDir, setOf(mediaId), emptySet(), null, deleteFileImpl = { false }
            )
        )
        assertFalse(
            com.deniscerri.ytdl.vault.ingest.VaultTraceScrubber.shredMatchingInfoJsonsInDir(
                infoDir, setOf(url), deleteFileImpl = { false }
            )
        )
        assertFalse(
            com.deniscerri.ytdl.vault.ingest.VaultTraceScrubber.scrubPicassoDiskCacheInDir(
                picassoDir, setOf(thumbUrl), deleteFileImpl = { false }
            )
        )
        assertTrue(scrubThumb.exists())
        assertTrue(artThumb.exists())
        assertTrue(infoFile.exists())
        assertTrue(picassoBody.exists())

        // 2) Real deletion removes every target and returns true
        assertTrue(com.deniscerri.ytdl.vault.ingest.VaultImporter.shredScrubThumbsInDir(scrubRoot, videoPath, length, lastMod))
        assertTrue(com.deniscerri.ytdl.vault.ingest.VaultImporter.shredArtThumbsInDir(artDir, setOf(mediaId), emptySet(), null))
        assertTrue(com.deniscerri.ytdl.vault.ingest.VaultTraceScrubber.shredMatchingInfoJsonsInDir(infoDir, setOf(url)))
        assertTrue(com.deniscerri.ytdl.vault.ingest.VaultTraceScrubber.scrubPicassoDiskCacheInDir(picassoDir, setOf(thumbUrl)))
        assertFalse(scrubBucket.exists())
        assertFalse(artThumb.exists())
        assertFalse(infoFile.exists())
        assertFalse(picassoMeta.exists())
        assertFalse(picassoBody.exists())

        // 3) Already-absent targets count as verified success (no infinite retry loop)
        assertTrue(com.deniscerri.ytdl.vault.ingest.VaultImporter.shredScrubThumbsInDir(scrubRoot, videoPath, length, lastMod))
        assertTrue(com.deniscerri.ytdl.vault.ingest.VaultImporter.shredArtThumbsInDir(artDir, setOf(mediaId), emptySet(), null))
        assertTrue(com.deniscerri.ytdl.vault.ingest.VaultTraceScrubber.shredMatchingInfoJsonsInDir(infoDir, setOf(url)))
        assertTrue(com.deniscerri.ytdl.vault.ingest.VaultTraceScrubber.scrubPicassoDiskCacheInDir(picassoDir, setOf(thumbUrl)))
    }

    @Test
    fun h02_realSyncFailureAbortsExportWhileUnsupportedProviderSyncIsTolerated() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 71).toByte() } }
        val itemRoot = VaultCryptoPrimitives.randomBytes(32)
        try {
            val exportDir = tempFolder.newFolder("h02_export")
            val cleanupDir = tempFolder.newFolder("h02_cleanup")
            val itemsDir = tempFolder.newFolder("h02_items")
            val uuid = java.util.UUID.randomUUID().toString()
            val plaintext = ByteArray(80_000) { idx -> ((idx * 11 + 3) and 0xFF).toByte() }
            val videoFile = VaultStorage.videoFile(itemsDir, uuid)
            VaultFileCipher.encryptStream(
                ByteArrayInputStream(plaintext),
                VaultFileCipher.UNKNOWN_LENGTH,
                videoFile,
                itemRoot,
                uuid,
            )

            // 1) Real I/O failure during fsync aborts export cleanly so encrypted vault copy is preserved
            assertThrows(java.io.IOException::class.java) {
                VaultRepository.executeDirectExportToDir(
                    candidateDir = exportDir,
                    cleanupDir = cleanupDir,
                    videoFile = videoFile,
                    itemRoot = itemRoot,
                    uuid = uuid,
                    preferredName = "sync_fail.mp4",
                    isCancelled = { false },
                    onProgress = { _, _ -> },
                    syncTmpFdImpl = { throw java.io.IOException("Simulated EIO on fsync") },
                )
            }
            assertEquals("Failed sync must remove both dest and tmp", 0, exportDir.listFiles()!!.size)
            assertEquals("Journal cleared after clean abort", 0, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)

            // 2) R-02: Strict errno classification via Os.fsync contract:
            //    ONLY positively identified unsupported errnos (EINVAL, EOPNOTSUPP, ENOSYS) are
            //    tolerated when allowUnsupported=true; EROFS, EBADF, EIO, ENOSPC, unknown errnos,
            //    and bare SyncFailedException MUST ALL fail so encrypted vault copy is preserved!
            class FakeErrnoException(val code: Int) : RuntimeException("errno=$code")
            val einval = 22
            val eopnotsupp = 95
            val enosys = 38
            val erofs = 30
            val ebadf = 9
            val eio = 5
            val enospc = 28
            val unsupportedSet = setOf(einval, eopnotsupp, enosys)
            val dummyFd = java.io.FileDescriptor()

            for (okErrno in unsupportedSet) {
                VaultStorage.syncFileDescriptorInternal(
                    fd = dummyFd,
                    allowUnsupported = true,
                    invokeOsFsync = { throw FakeErrnoException(okErrno) },
                    extractErrno = { (it as? FakeErrnoException)?.code },
                    isUnsupportedErrno = { it in unsupportedSet },
                )
                assertThrows(java.io.IOException::class.java) {
                    VaultStorage.syncFileDescriptorInternal(
                        fd = dummyFd,
                        allowUnsupported = false,
                        invokeOsFsync = { throw FakeErrnoException(okErrno) },
                        extractErrno = { (it as? FakeErrnoException)?.code },
                        isUnsupportedErrno = { it in unsupportedSet },
                    )
                }
            }

            for (fatalErrno in listOf(erofs, ebadf, eio, enospc, 999)) {
                assertThrows(java.io.IOException::class.java) {
                    VaultStorage.syncFileDescriptorInternal(
                        fd = dummyFd,
                        allowUnsupported = true,
                        invokeOsFsync = { throw FakeErrnoException(fatalErrno) },
                        extractErrno = { (it as? FakeErrnoException)?.code },
                        isUnsupportedErrno = { it in unsupportedSet },
                    )
                }
            }

            // Indeterminate SyncFailedException (no errno) MUST NEVER be swallowed even with allowUnsupported=true
            assertThrows(java.io.SyncFailedException::class.java) {
                VaultStorage.syncFileDescriptor(dummyFd, allowUnsupported = true)
            }
            assertThrows(java.io.SyncFailedException::class.java) {
                VaultStorage.syncFileDescriptor(dummyFd, allowUnsupported = false)
            }
        } finally {
            codec.testWrapKeyProvider = null
            itemRoot.fill(0)
        }
    }

    @Test
    fun r01_legacyV1ExportJournalsParseWithoutNpeAndPreserveConservatively() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 83).toByte() } }
        try {
            val exportDir = tempFolder.newFolder("r01_export")
            val cleanupDir = tempFolder.newFolder("r01_cleanup")

            // 1) Actual raw v1 3-field JSON (no schemaVersion, no phase, no contentUri, no expectedBytes)
            //    where tmpFile is absent and destFile is non-empty -> must parse without NPE,
            //    preserve destFile conservatively (reported in preservedLegacy, NOT cleaned!).
            val legacyPreservedDest = File(exportDir, "legacy_video.mp4").apply {
                writeBytes(ByteArray(32_768) { 0x5A })
            }
            val txLegacy1 = java.util.UUID.randomUUID().toString()
            val v1Json1 = """{"txId":"$txLegacy1","tmpPath":"${File(exportDir, ".tmp_old1.part").absolutePath.replace("\\", "\\\\")}","reservedDestPath":"${legacyPreservedDest.absolutePath.replace("\\", "\\\\")}"}"""
            val enc1 = codec.encryptAuxBlob(v1Json1.toByteArray(Charsets.UTF_8), "export_temp")
            File(cleanupDir, "$txLegacy1.export.enc").writeBytes(enc1)

            // 2) Actual raw v1 3-field JSON where tmpFile IS still present -> delete both partial files
            val legacyTmp = File(exportDir, ".tmp_old2.part").apply { writeBytes(ByteArray(4096) { 0x22 }) }
            val legacyPartialDest = File(exportDir, "legacy_partial.mp4").apply { writeBytes(ByteArray(1024) { 0x33 }) }
            val txLegacy2 = java.util.UUID.randomUUID().toString()
            val v1Json2 = """{"txId":"$txLegacy2","tmpPath":"${legacyTmp.absolutePath.replace("\\", "\\\\")}","reservedDestPath":"${legacyPartialDest.absolutePath.replace("\\", "\\\\")}"}"""
            val enc2 = codec.encryptAuxBlob(v1Json2.toByteArray(Charsets.UTF_8), "export_temp")
            File(cleanupDir, "$txLegacy2.export.enc").writeBytes(enc2)

            val summary = VaultRepository.cleanupInterruptedExportTempsInDirDetailed(cleanupDir)
            assertEquals("Legacy with missing tmp must be preserved conservatively", 1, summary.preservedLegacy)
            assertEquals("Legacy with present tmp must be cleaned", 1, summary.cleaned)
            assertEquals(0, summary.preservedPublished)
            assertEquals(0, summary.pendingRetry)
            assertTrue("Legacy non-empty dest must survive", legacyPreservedDest.exists())
            assertEquals(32_768L, legacyPreservedDest.length())
            assertFalse("Legacy partial dest must be deleted", legacyPartialDest.exists())
            assertFalse("Legacy tmp must be deleted", legacyTmp.exists())
            assertEquals(0, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)
        } finally {
            codec.testWrapKeyProvider = null
        }
    }

    @Test
    fun r03_r04_uriExportPersistsPublishedBeforeClearAndHandlesUnavailableStorageSafely() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 89).toByte() } }
        try {
            val cleanupDir = tempFolder.newFolder("r03_r04_cleanup")

            // 1) R-03: Complete URI export, force journal removal to fail without altering journal contents.
            //    Journal MUST already contain phase=PUBLISHED so startup recovery NEVER deletes the document!
            val txId = VaultRepository.executeUriExport(
                cleanupDir = cleanupDir,
                contentUri = "content://com.android.externalstorage.documents/document/primary%3AMovies%2Fvid.mp4",
                expectedBytes = 65_536L,
                isCancelled = { false },
                writePayload = {},
                publishUri = {},
                deleteUri = { fail("deleteUri must not be called on success") ; false },
                clearRecordImpl = { _, _ -> false }, // simulate journal unlink failure!
            )
            val survivingJournal = File(cleanupDir, "$txId.export.enc")
            assertTrue("Journal remains on disk after simulated unlink failure", survivingJournal.exists())
            val decryptedJson = String(codec.decryptAuxBlob(survivingJournal.readBytes(), "export_temp")!!, Charsets.UTF_8)
            val parsed = VaultRepository.ExportTempRecord.fromJsonString(decryptedJson)!!
            assertEquals(VaultRepository.EXPORT_PHASE_PUBLISHED, parsed.phase)

            // Startup recovery sees PUBLISHED -> preserves document (never invokes deleteUri) & removes journal
            val pubSummary = VaultRepository.cleanupInterruptedExportTempsInDirDetailed(
                cleanupDir = cleanupDir,
                deleteUri = { fail("Recovery MUST NOT delete a PUBLISHED URI export") ; VaultRepository.UriCleanupOutcome.DELETED_OR_ABSENT },
            )
            assertEquals(1, pubSummary.preservedPublished)
            assertEquals(0, pubSummary.cleaned)
            assertFalse(survivingJournal.exists())

            // 2) R-03: MediaStore publishUri fails (e.g. update() == 0) -> deletes URI & throws (preserving vault copy)
            var deletedOnPublishFail = false
            assertThrows(java.io.IOException::class.java) {
                VaultRepository.executeUriExport(
                    cleanupDir = cleanupDir,
                    contentUri = "content://media/external_primary/video/media/999",
                    expectedBytes = 65_536L,
                    isCancelled = { false },
                    writePayload = {},
                    publishUri = { throw java.io.IOException("MediaStore update returned 0") },
                    deleteUri = { deletedOnPublishFail = true; true },
                )
            }
            assertTrue(deletedOnPublishFail)
            assertEquals(0, cleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)

            // 3) R-03: Crash right after MediaStore IS_PENDING=0 before PUBLISHED persisted ->
            //    recovery detects ALREADY_PUBLISHED and preserves document!
            val msCrashTx = java.util.UUID.randomUUID().toString()
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(
                    txId = msCrashTx,
                    contentUri = "content://media/external_primary/video/media/777",
                    phase = VaultRepository.EXPORT_PHASE_WRITING,
                    expectedBytes = 50_000L,
                ),
            )
            val msSummary = VaultRepository.cleanupInterruptedExportTempsInDirDetailed(
                cleanupDir = cleanupDir,
                deleteUri = { VaultRepository.UriCleanupOutcome.ALREADY_PUBLISHED },
            )
            assertEquals(1, msSummary.preservedPublished)
            assertEquals(0, msSummary.cleaned)

            // 4) R-04: Disconnect storage -> restart 10 times over 2 days -> reconnect -> cleanup succeeds!
            val t0 = 1_700_000_000_000L
            val sdTx = java.util.UUID.randomUUID().toString()
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(
                    txId = sdTx,
                    contentUri = "content://com.android.externalstorage.documents/document/sdcard%3Apartial.mp4",
                    phase = VaultRepository.EXPORT_PHASE_WRITING,
                    expectedBytes = 10_000L,
                    createdAtMs = t0,
                ),
            )
            for (restart in 1..10) {
                val s = VaultRepository.cleanupInterruptedExportTempsInDirDetailed(
                    cleanupDir = cleanupDir,
                    deleteUri = { VaultRepository.UriCleanupOutcome.RETRY_LATER },
                    nowMs = { t0 + restart * 3_600_000L },
                )
                assertEquals(1, s.pendingRetry)
                assertEquals(0, s.abandonedByTtl)
                assertEquals(0, s.cleaned)
                assertTrue("Record must survive repeated restarts while storage disconnected", File(cleanupDir, "$sdTx.export.enc").exists())
            }
            // Storage reconnected on restart #11 -> cleanup succeeds!
            val reconnected = VaultRepository.cleanupInterruptedExportTempsInDirDetailed(
                cleanupDir = cleanupDir,
                deleteUri = { VaultRepository.UriCleanupOutcome.DELETED_OR_ABSENT },
                nowMs = { t0 + 11 * 3_600_000L },
            )
            assertEquals(1, reconnected.cleaned)
            assertFalse(File(cleanupDir, "$sdTx.export.enc").exists())

            // 5) R-04 / High #1: Bounded TTL retirement retains NEEDS_ATTENTION record (NEVER silently drops or claims deleted!)
            val ttlTx = java.util.UUID.randomUUID().toString()
            VaultRepository.persistExportTempRecord(
                cleanupDir,
                VaultRepository.ExportTempRecord(
                    txId = ttlTx,
                    contentUri = "content://com.android.externalstorage.documents/document/lost_usb%3Apartial.mp4",
                    phase = VaultRepository.EXPORT_PHASE_WRITING,
                    retryCount = VaultRepository.MAX_URI_CLEANUP_RETRIES - 1,
                    createdAtMs = t0,
                ),
            )
            val ttlSummary = VaultRepository.cleanupInterruptedExportTempsInDirDetailed(
                cleanupDir = cleanupDir,
                deleteUri = { VaultRepository.UriCleanupOutcome.RETRY_LATER },
                nowMs = { t0 + VaultRepository.MAX_URI_CLEANUP_AGE_MS + 1_000L },
            )
            assertEquals(1, ttlSummary.abandonedByTtl)
            assertEquals(1, ttlSummary.needsUserAttention)
            assertEquals("Unresolved TTL tracking must NEVER be reported as confirmed deleted", 0, ttlSummary.cleaned)
            assertTrue("Tracking record must stay retained for user warning", File(cleanupDir, "$ttlTx.export.enc").exists())
            assertEquals(1, VaultRepository.listUnresolvedExportCleanupsInDir(cleanupDir).size)
        } finally {
            codec.testWrapKeyProvider = null
        }
    }

    @Test
    fun r05_startupRecoveryIsolatesStageFailuresSurvivesCallerCancellationAndRetriesSelectively() {
        try {
            // 1) Stage failure isolation + selective retry of ONLY failed stages
            VaultStorage.resetStartupRecoveryForTest(markSucceeded = false)
            val runs = mutableMapOf<VaultStorage.RecoveryStage, Int>()
            var failSelected = true
            val stages: List<Pair<VaultStorage.RecoveryStage, suspend () -> Int>> = listOf(
                VaultStorage.RecoveryStage.WIPE_HOOK to {
                    runs[VaultStorage.RecoveryStage.WIPE_HOOK] = (runs[VaultStorage.RecoveryStage.WIPE_HOOK] ?: 0) + 1
                    0
                },
                VaultStorage.RecoveryStage.ORPHAN_TEMP_DIRS to {
                    runs[VaultStorage.RecoveryStage.ORPHAN_TEMP_DIRS] = (runs[VaultStorage.RecoveryStage.ORPHAN_TEMP_DIRS] ?: 0) + 1
                    if (failSelected) throw java.io.IOException("Transient temp dir error")
                    0
                },
                VaultStorage.RecoveryStage.INCOMPLETE_INGESTS to {
                    runs[VaultStorage.RecoveryStage.INCOMPLETE_INGESTS] = (runs[VaultStorage.RecoveryStage.INCOMPLETE_INGESTS] ?: 0) + 1
                    0
                },
                VaultStorage.RecoveryStage.INTERRUPTED_EXPORT_TEMPS to {
                    runs[VaultStorage.RecoveryStage.INTERRUPTED_EXPORT_TEMPS] = (runs[VaultStorage.RecoveryStage.INTERRUPTED_EXPORT_TEMPS] ?: 0) + 1
                    if (failSelected) throw java.io.IOException("Transient export recovery error")
                    0
                },
            )

            val firstResult = runBlocking {
                VaultStorage.runStartupRecoveryInternal(forceRetryFailed = false, stages = stages)
            }
            assertFalse("Partial failure must NOT report succeeded", firstResult.succeeded)
            assertEquals(setOf(VaultStorage.RecoveryStage.WIPE_HOOK, VaultStorage.RecoveryStage.INCOMPLETE_INGESTS), firstResult.completedStages)
            assertEquals(setOf(VaultStorage.RecoveryStage.ORPHAN_TEMP_DIRS, VaultStorage.RecoveryStage.INTERRUPTED_EXPORT_TEMPS), firstResult.failedStages.keys)

            // Selective retry runs ONLY the failed stages and marks succeeded
            failSelected = false
            val secondResult = runBlocking {
                VaultStorage.runStartupRecoveryInternal(forceRetryFailed = true, stages = stages)
            }
            assertTrue(secondResult.succeeded)
            assertEquals(1, runs[VaultStorage.RecoveryStage.WIPE_HOOK])
            assertEquals(1, runs[VaultStorage.RecoveryStage.INCOMPLETE_INGESTS])
            assertEquals(2, runs[VaultStorage.RecoveryStage.ORPHAN_TEMP_DIRS])
            assertEquals(2, runs[VaultStorage.RecoveryStage.INTERRUPTED_EXPORT_TEMPS])

            // 2) Cancelling the initiating caller does NOT cancel the app-owned recovery job
            VaultStorage.resetStartupRecoveryForTest(markSucceeded = false)
            val stageStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
            val allowFinish = kotlinx.coroutines.CompletableDeferred<Unit>()
            var recoveryCompleted = false
            val cancelStages: List<Pair<VaultStorage.RecoveryStage, suspend () -> Int>> = listOf(
                VaultStorage.RecoveryStage.INCOMPLETE_INGESTS to {
                    stageStarted.complete(Unit)
                    allowFinish.await()
                    recoveryCompleted = true
                    0
                },
            )
            runBlocking {
                val callerA = async {
                    VaultStorage.runStartupRecoveryInternal(stages = cancelStages)
                }
                stageStarted.await()
                callerA.cancel()
                allowFinish.complete(Unit)
                val callerBResult = VaultStorage.runStartupRecoveryInternal(stages = cancelStages)
                assertTrue("App-owned recovery job must complete even if initiating caller cancelled", recoveryCompleted)
                assertTrue(callerBResult.succeeded)
            }

            // 3) Incomplete stages (remaining pending records > 0, e.g. disconnected SD card) remain
            //    eligible for selective retry without marking wipeCleanupFailed or re-running completed stages
            VaultStorage.resetStartupRecoveryForTest(markSucceeded = false)
            var hookRuns = 0
            var traceRuns = 0
            var exportRuns = 0
            var traceRemaining = 2
            var exportRemaining = 1
            val incompleteStagesList: List<Pair<VaultStorage.RecoveryStage, suspend () -> Int>> = listOf(
                VaultStorage.RecoveryStage.WIPE_HOOK to {
                    hookRuns++
                    0
                },
                VaultStorage.RecoveryStage.PENDING_TRACE_CLEANUPS to {
                    traceRuns++
                    traceRemaining
                },
                VaultStorage.RecoveryStage.INTERRUPTED_EXPORT_TEMPS to {
                    exportRuns++
                    exportRemaining
                },
            )
            val partialRes = runBlocking {
                VaultStorage.runStartupRecoveryInternal(forceRetryFailed = false, stages = incompleteStagesList)
            }
            assertFalse("Remaining pending records must keep succeeded=false", partialRes.succeeded)
            assertFalse("Incomplete external cleanup must NOT brick Vault unlock", partialRes.wipeCleanupFailed)
            assertEquals(setOf(VaultStorage.RecoveryStage.WIPE_HOOK), partialRes.completedStages)
            assertEquals(
                mapOf(
                    VaultStorage.RecoveryStage.PENDING_TRACE_CLEANUPS to 2,
                    VaultStorage.RecoveryStage.INTERRUPTED_EXPORT_TEMPS to 1,
                ),
                partialRes.incompleteStages,
            )

            // Reconnect storage -> selective retry runs ONLY incomplete stages
            traceRemaining = 0
            exportRemaining = 0
            val drainedRes = runBlocking {
                VaultStorage.runStartupRecoveryInternal(forceRetryFailed = true, stages = incompleteStagesList)
            }
            assertTrue(drainedRes.succeeded)
            assertTrue(drainedRes.incompleteStages.isEmpty())
            assertEquals(1, hookRuns)
            assertEquals(2, traceRuns)
            assertEquals(2, exportRuns)
        } finally {
            VaultStorage.resetStartupRecoveryForTest(markSucceeded = true)
        }
    }

    @Test
    fun r06_wipeBlocksStaleJournalKeyRecreationDrainsRollbacksAndReportsUnresolvedExternal() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        var keyProviderCalls = 0
        codec.testWrapKeyProvider = {
            keyProviderCalls++
            ByteArray(32) { (it + 97).toByte() }
        }
        val activeTx = java.util.UUID.randomUUID().toString()
        try {
            val cleanupDir = tempFolder.newFolder("r06_cleanup")

            // 1) Stale export & trace journal writes after wipeGeneration bump MUST fail inside
            //    journalWriteLock BEFORE touching VaultEnvelopeCodec (zero Keystore key recreation!)
            val staleWipeGen = VaultStorage.wipeGeneration.get()
            VaultStorage.wipeGeneration.incrementAndGet()

            assertThrows(java.io.IOException::class.java) {
                VaultRepository.persistExportTempRecord(
                    cleanupDir = cleanupDir,
                    record = VaultRepository.ExportTempRecord(txId = "stale-exp", contentUri = "content://test/1"),
                    expectedWipeGen = staleWipeGen,
                )
            }
            assertThrows(java.io.IOException::class.java) {
                com.deniscerri.ytdl.vault.ingest.VaultImporter.persistPendingTraceCleanup(
                    cleanupDir = cleanupDir,
                    record = com.deniscerri.ytdl.vault.ingest.VaultImporter.SerializedTraceCleanup(uuid = "stale-trace"),
                    expectedWipeGen = staleWipeGen,
                )
            }
            assertEquals("Stale journal write must NEVER invoke Keystore key provider after wipe", 0, keyProviderCalls)
            assertEquals("Stale journal write must create ZERO files", 0, cleanupDir.listFiles()!!.size)

            // 2) Bounded shutdown drains active export rollback (which briefly acquires journalWriteLock)
            //    without deadlocking!
            VaultRepository.activeExportTxIds.add(activeTx)
            val rollbackThread = Thread {
                Thread.sleep(60L)
                synchronized(VaultStorage.journalWriteLock) {
                    // Simulates rollback checking wipeGeneration under journalWriteLock
                }
                VaultRepository.activeExportTxIds.remove(activeTx)
            }
            rollbackThread.start()
            val drained = VaultStorage.awaitActiveTransactionsDrain(
                timeoutMs = 1_500L,
                isIdle = { VaultRepository.activeExportTxIds.isEmpty() },
            )
            rollbackThread.join(1_000L)
            assertTrue("Bounded shutdown must wait cleanly for active rollback without deadlock", drained)

            // Hung operation respects timeout bound rather than blocking wipe indefinitely
            VaultRepository.activeExportTxIds.add(activeTx)
            val timedOut = VaultStorage.awaitActiveTransactionsDrain(
                timeoutMs = 60L,
                isIdle = { VaultRepository.activeExportTxIds.isEmpty() },
            )
            assertFalse(timedOut)

            // 3) VaultWipeResult distinguishes internal cryptographic erasure, unresolved external
            //    artifacts, and unverified sweep errors/timeouts
            val erasedWithUnreachableSd = VaultWipeResult(allClean = true, unresolvedExternalCount = 2)
            assertTrue(erasedWithUnreachableSd.allClean)
            assertFalse(erasedWithUnreachableSd.externalCleanupVerified)
            assertFalse(erasedWithUnreachableSd.allExternalVerifiedRemoved)
            val erasedWithUnverifiedSweep = VaultWipeResult(
                allClean = true,
                unresolvedExternalCount = 0,
                externalCleanupVerified = false,
            )
            assertTrue(erasedWithUnverifiedSweep.allClean)
            assertFalse(erasedWithUnverifiedSweep.externalCleanupVerified)
            assertFalse(
                "Exception/timeout during external sweep must NEVER report allExternalVerifiedRemoved",
                erasedWithUnverifiedSweep.allExternalVerifiedRemoved,
            )
            val failedInternalKey = VaultWipeResult(allClean = false, errors = listOf("envelope_key:IOException"), unresolvedExternalCount = 0)
            assertFalse(failedInternalKey.allClean)
            assertFalse(failedInternalKey.allExternalVerifiedRemoved)

            // 4) Stale PendingTraceCleanup carrying admittedWipeGen from before wipe MUST NOT recreate
            //    a journal or Keystore key inside cleanupTracesInDir()
            val tokenBeforeWipe = com.deniscerri.ytdl.vault.ingest.VaultImporter.PendingTraceCleanup(
                uuid = "stale-os-delete-uuid",
                filePath = "/storage/emulated/0/Movies/test.mp4",
                contentUri = null,
                playbackMediaId = null,
                historyId = null,
                admittedWipeGen = staleWipeGen,
            )
            val keyCallsBefore = keyProviderCalls
            val cleanupRan = runBlocking {
                com.deniscerri.ytdl.vault.ingest.VaultImporter.cleanupTracesInDir(
                    cleanupDir = cleanupDir,
                    token = tokenBeforeWipe,
                    runCleanup = { true },
                )
            }
            assertTrue(cleanupRan)
            assertEquals("Stale cleanupTraces must NEVER recreate Keystore key after wipe", keyCallsBefore, keyProviderCalls)
            assertEquals("Stale cleanupTraces must create ZERO journal files after wipe", 0, cleanupDir.listFiles()!!.size)

            // 5) Pre-wipe external sweep enforces a strict timeout bound on hung providers and surfaces
            //    unverified state on both timeout and exception
            val hungStartMs = System.nanoTime()
            val timeoutOutcome = VaultStorage.runBoundedExternalSweep(timeoutMs = 80L) {
                Thread.sleep(5_000L)
                VaultStorage.ExternalSweepOutcome(unresolvedCount = 0, verified = true)
            }
            val hungElapsedMs = (System.nanoTime() - hungStartMs) / 1_000_000L
            assertTrue("Hung provider sweep must time out", timeoutOutcome.timedOut)
            assertFalse("Timed-out sweep must report verified=false", timeoutOutcome.verified)
            assertTrue("Bounded sweep must cut off promptly instead of waiting 5s (elapsed=${hungElapsedMs}ms)", hungElapsedMs < 1_000L)

            val thrownOutcome = VaultStorage.runBoundedExternalSweep(timeoutMs = 500L) {
                throw IllegalStateException("provider crashed")
            }
            assertFalse(thrownOutcome.timedOut)
            assertFalse("Throwing sweep must report verified=false", thrownOutcome.verified)
            assertTrue(thrownOutcome.unresolvedCount >= 1)
        } finally {
            VaultRepository.activeExportTxIds.remove(activeTx)
            codec.testWrapKeyProvider = null
        }
    }

    @Test
    fun vaultSettings_liveScrubPreviewDefaultsTrueAndIgnoresLegacyScrubPreviewMini() {
        val defaults = VaultSettings()
        assertTrue("VaultSettings.liveScrubPreview must default to true", defaults.liveScrubPreview)

        val disabledJson = defaults.copy(liveScrubPreview = false).toJsonString()
        val disabledRestored = VaultSettings.fromJsonString(disabledJson)
        assertFalse(disabledRestored.liveScrubPreview)

        val enabledRestored = VaultSettings.fromJsonString(defaults.toJsonString())
        assertTrue(enabledRestored.liveScrubPreview)

        // Legacy encrypted settings JSON containing removed "scrubPreviewMini" key must still
        // deserialize cleanly and default liveScrubPreview to true.
        val legacyJson = """{"scrubPreviewMini":true,"showRemainingTime":true,"autoWipeThreshold":0}"""
        val legacyRestored = VaultSettings.fromJsonString(legacyJson)
        assertTrue(legacyRestored.liveScrubPreview)
        assertTrue(legacyRestored.showRemainingTime)
        assertEquals(0, legacyRestored.autoWipeThreshold)
    }

    @Test
    fun theftDetector_ignoresHorizontalRotationAndLandscapeGripButCatchesRealSnatches() {
        var triggers = 0
        val detector = com.deniscerri.ytdl.vault.VaultTheftDetector(
            sensorManager = null,
            mainHandler = null,
            onSnatchDetected = { triggers++ },
            lockSessionOnSnatch = false,
        )

        // 1) Brisk horizontal 90-degree phone flip (dominant Z-axis gyro + 1-sample wrist stop-jerk
        //    + left thumb already resting over top-bezel proximity sensor) MUST NOT lock!
        detector.startForTest(VaultTheftSensitivity.BALANCED, nowMs = 1_000L)
        detector.onProximitySample(0.0f, now = 1_100L) // already covered at start / landscape grip
        detector.onGyroSample(gx = 0.7f, gy = 0.5f, gz = 6.2f, now = 2_000L) // flat Z-axis screen turn
        detector.onLinearAccelSample(mag = 22.0f, now = 2_020L) // brief 1-sample stop-jerk
        detector.onLinearAccelSample(mag = 3.0f, now = 2_040L)
        assertEquals("Normal horizontal flip must NOT trigger theft lock", 0, triggers)

        // 2) Orientation-change grace window suppresses even strong transients right during rotation
        detector.notifyOrientationChanged(nowMs = 3_000L)
        for (i in 0 until 5) {
            detector.onLinearAccelSample(mag = 24.0f, now = 3_100L + i * 20L)
        }
        detector.onGyroSample(gx = 4.5f, gy = 1.0f, gz = 0.5f, now = 3_220L)
        assertEquals("Orientation grace window must suppress lock", 0, triggers)

        // 3) Single-sample bump + 3D tilt MUST NOT trigger (not a sustained yank)
        detector.onLinearAccelSample(mag = 22.0f, now = 5_000L)
        detector.onLinearAccelSample(mag = 2.0f, now = 5_020L)
        detector.onGyroSample(gx = 4.5f, gy = 1.0f, gz = 0.2f, now = 5_060L)
        assertEquals("Single-sample bump must NOT trigger theft lock", 0, triggers)

        // 4) Genuine sustained snatch yank + out-of-plane 3D tilt wrench MUST trigger!
        detector.onLinearAccelSample(mag = 2.0f, now = 6_000L)
        detector.onLinearAccelSample(mag = 22.0f, now = 6_020L)
        detector.onLinearAccelSample(mag = 24.0f, now = 6_040L)
        detector.onLinearAccelSample(mag = 25.0f, now = 6_060L)
        detector.onLinearAccelSample(mag = 22.0f, now = 6_080L)
        detector.onGyroSample(gx = 4.2f, gy = 1.5f, gz = 0.4f, now = 6_140L)
        assertEquals("Sustained yank + 3D tilt MUST trigger theft lock", 1, triggers)

        // 5) Genuine sustained yank + *fresh* proximity cover afterward (pocket/face-down) MUST trigger!
        triggers = 0
        detector.startForTest(VaultTheftSensitivity.BALANCED, nowMs = 10_000L)
        detector.onProximitySample(5.0f, now = 10_100L) // initially uncovered
        detector.onLinearAccelSample(mag = 2.0f, now = 11_000L)
        detector.onLinearAccelSample(mag = 21.0f, now = 11_020L)
        detector.onLinearAccelSample(mag = 23.0f, now = 11_040L)
        detector.onLinearAccelSample(mag = 24.0f, now = 11_060L)
        detector.onLinearAccelSample(mag = 22.0f, now = 11_080L)
        assertEquals("Yank alone without secondary signal must wait", 0, triggers)
        detector.onProximitySample(0.0f, now = 11_300L) // newly covered 220ms after yank
        assertEquals("Sustained yank + fresh proximity cover MUST trigger theft lock", 1, triggers)
    }

    @Test
    fun sessionManager_onLockListenerFiresOnLockAndZeroizeEvenWhenThrowing() {
        var calls = 0
        val throwingListener: () -> Unit = { throw IllegalStateException("simulated listener error") }
        val countingListener: () -> Unit = { calls++ }
        VaultSessionManager.registerOnLockListener(throwingListener)
        VaultSessionManager.registerOnLockListener(countingListener)
        try {
            VaultSessionManager.lockAndZeroize()
            assertEquals("Lock listener must fire synchronously on lockAndZeroize()", 1, calls)
            VaultSessionManager.lockAndZeroize()
            assertEquals("Lock listener must fire on repeated lockAndZeroize()", 2, calls)
        } finally {
            VaultSessionManager.unregisterOnLockListener(throwingListener)
            VaultSessionManager.unregisterOnLockListener(countingListener)
        }
    }

    @Test
    fun vaultDownloadQueue_sanitizeForVaultStreaming_stripsUnsupportedAndSplitsMergedFormatId() {
        val raw = DownloadItem(
            id = 42L,
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            title = "Test",
            author = "Author",
            thumb = "",
            duration = "03:30",
            type = DownloadType.audio,
            playlistTitle = "",
            format = Format(format_id = "299+251"),
            container = "mp4",
            allFormats = arrayListOf(),
            downloadPath = "/sdcard/Download",
            website = "youtube",
            downloadSize = "",
            playlistURL = "",
            audioPreferences = AudioPreferences(),
            videoPreferences = VideoPreferences(
                embedSubs = true,
                writeSubs = true,
                writeAutoSubs = true,
                sponsorBlockFilters = arrayListOf("sponsor", "intro"),
                recodeVideo = true,
                alsoDownloadAsAudio = true,
                splitByChapters = true,
                liveFromStart = true,
                cropValues = "10:10:100:100",
                audioFormatIDs = arrayListOf(),
            ),
            extraCommands = "--exec evil",
            customFileNameTemplate = "",
            SaveThumb = true,
            status = "",
            downloadStartTime = 1_900_000_000_000L,
            logID = null,
            downloadSections = "*00:00-00:10",
            incognito = false,
            vaultMode = false,
        )

        val clean = com.deniscerri.ytdl.vault.download.VaultDownloadQueue.sanitizeForVaultStreaming(
            raw,
            jobUuid = "11111111-2222-4333-8444-555555555555",
        )
        assertEquals(DownloadType.video, clean.type)
        assertTrue(clean.vaultMode)
        assertTrue(clean.incognito)
        assertFalse(clean.SaveThumb)
        assertEquals(0L, clean.downloadStartTime)
        assertEquals("", clean.extraCommands)
        assertEquals("", clean.downloadSections)
        assertEquals("299", clean.format.format_id)
        assertEquals(listOf("251"), clean.videoPreferences.audioFormatIDs)
        assertTrue(clean.videoPreferences.sponsorBlockFilters.isEmpty())
        assertFalse(clean.videoPreferences.recodeVideo)
        assertFalse(clean.videoPreferences.embedSubs)
        assertFalse(clean.videoPreferences.writeSubs)
        assertFalse(clean.videoPreferences.writeAutoSubs)
        assertFalse(clean.videoPreferences.splitByChapters)
        assertFalse(clean.videoPreferences.liveFromStart)
        assertFalse(clean.videoPreferences.alsoDownloadAsAudio)
        assertEquals("", clean.videoPreferences.cropValues)
    }

    @Test
    fun vaultStorage_sanitizeExportFileName_stripsSafPrefixesTraversalAndCapsUtf8() {
        assertEquals(
            "clip.mp4",
            VaultStorage.sanitizeExportFileName("primary:Movies/Sub/clip.mp4", fallbackTitle = "ignored"),
        )
        assertEquals(
            "evil.mp4",
            VaultStorage.sanitizeExportFileName("../../evil.mp4", fallbackTitle = "ignored"),
        )
        val dotDot = VaultStorage.sanitizeExportFileName("..", fallbackTitle = "My Title", mimeType = "video/x-matroska")
        assertTrue("Expected sanitized fallback with .mkv, got $dotDot", dotDot.endsWith(".mkv"))
        assertFalse(dotDot.contains(".."))
        assertFalse(dotDot.contains("/"))

        val longUtf8 = "अ".repeat(120) + ".webm"
        val capped = VaultStorage.sanitizeExportFileName(longUtf8, mimeType = "video/webm")
        assertTrue("UTF-8 length must be <= 180 bytes, got ${capped.toByteArray(Charsets.UTF_8).size}",
            capped.toByteArray(Charsets.UTF_8).size <= 180)
        assertTrue(capped.endsWith(".webm"))
    }

    @Test
    fun vaultEnvelope_deviceBoundDecoyNeverStrandedAndLegacyPepperedDecoyRescued() {
        val primaryPw = "Primary_Vault_Pass_2026!"
        val decoyPw = "Decoy_Vault_Pass_2026!#9"
        val pepperKey = VaultCryptoPrimitives.randomBytes(32)
        fun fakePepper(salt: ByteArray): ByteArray =
            VaultCryptoPrimitives.hkdfSha256(pepperKey, salt, "test-device-pepper")

        val primarySalt = VaultCryptoPrimitives.randomBytes(16)
        val created = VaultEnvelopeEngine.createNew(
            passwordChars = primaryPw.toCharArray(),
            iterations = 5_000,
            useArgon2id = false,
            primarySaltOverride = primarySalt,
            devicePepper = fakePepper(primarySalt),
        )
        val primaryUnlock = VaultEnvelopeEngine.unlockWithPassword(
            envelope = created.envelope,
            passwordChars = primaryPw.toCharArray(),
            nowMs = 1_000L,
            nowElapsedMs = 1_000L,
            bootCount = 1,
            devicePepperForSalt = ::fakePepper,
        ) as VaultEnvelopeEngine.UnlockOutcome.Success
        val primarySlot = primaryUnlock.matchedSlotIndex

        // Create Decoy while Device-Bound is ON (Decoy must NOT be peppered, VA-H13)
        val withDecoy = VaultEnvelopeEngine.setDecoyPassword(
            envelope = created.envelope,
            decoyPasswordChars = decoyPw.toCharArray(),
            primarySlotIndex = primarySlot,
            devicePepper = fakePepper(VaultCryptoPrimitives.randomBytes(16)),
        )

        // Toggle Device-Bound OFF on Primary
        val disabledDeviceBound = VaultEnvelopeEngine.rewrapPrimaryPassword(
            envelope = withDecoy,
            currentDek = primaryUnlock.dek,
            newPasswordChars = primaryPw.toCharArray(),
            primarySlotIndex = primarySlot,
            devicePepper = null,
            upgradeToArgon2 = false,
        )
        primaryUnlock.dek.fill(0)
        assertFalse(disabledDeviceBound.deviceBoundEnabled)

        // Decoy MUST still unlock cleanly without device pepper!
        val decoyOutcome = VaultEnvelopeEngine.unlockWithPassword(
            envelope = disabledDeviceBound,
            passwordChars = decoyPw.toCharArray(),
            nowMs = 2_000L,
            nowElapsedMs = 2_000L,
            bootCount = 1,
            devicePepperForSalt = null,
        )
        assertTrue("Decoy must remain unlockable after disabling Device-Bound", decoyOutcome is VaultEnvelopeEngine.UnlockOutcome.Success)
        assertTrue((decoyOutcome as VaultEnvelopeEngine.UnlockOutcome.Success).isDecoy)
        decoyOutcome.dek.fill(0)

        // Also test rescue path for an older already-peppered Decoy slot when deviceBoundEnabled == false
        val decoySlotIdx = 1 - primarySlot
        val legacyPepperedSalt = VaultCryptoPrimitives.randomBytes(16)
        val legacyDecoyDek = VaultCryptoPrimitives.randomBytes(32)
        val decoyPepper = fakePepper(legacyPepperedSalt)
        val combinedSecret = byteArrayOf(1, 0) + decoyPepper
        val rawPbkdf = VaultCryptoPrimitives.pbkdf2HmacSha256(
            decoyPw.toCharArray(),
            legacyPepperedSalt,
            disabledDeviceBound.kdfIterations,
        )
        val mixedMaster = VaultCryptoPrimitives.hkdfSha256(
            ikm = rawPbkdf + combinedSecret,
            salt = legacyPepperedSalt,
            info = "ytdlnis-vault-extra-secret-v1",
        )
        val legacyPepperedKek = VaultCryptoPrimitives.hkdfSha256(
            ikm = mixedMaster,
            salt = legacyPepperedSalt,
            info = "ytdlnis-vault-kek-v1",
        )
        val legacyIv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val legacyCt = VaultCryptoPrimitives.encryptGcm(
            legacyPepperedKek,
            legacyIv,
            legacyDecoyDek,
            "ytdlnis-vault-slot-v3".toByteArray(Charsets.UTF_8),
        )
        legacyPepperedKek.fill(0)
        val slotsWithOldPepperedDecoy = disabledDeviceBound.slots.toMutableList()
        slotsWithOldPepperedDecoy[decoySlotIdx] = VaultKeySlot(
            saltB64 = VaultCryptoPrimitives.encodeBase64(legacyPepperedSalt),
            wrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(legacyIv),
            wrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(legacyCt),
            kdfAlgorithm = disabledDeviceBound.kdfAlgorithm,
            kdfIterations = disabledDeviceBound.kdfIterations,
        )
        val rescuedEnv = disabledDeviceBound.copy(slots = slotsWithOldPepperedDecoy)
        val rescued = VaultEnvelopeEngine.unlockWithPassword(
            envelope = rescuedEnv,
            passwordChars = decoyPw.toCharArray(),
            nowMs = 3_000L,
            nowElapsedMs = 3_000L,
            bootCount = 1,
            legacyRescuePepperForSalt = ::fakePepper,
        )
        assertTrue("Legacy peppered Decoy must be rescued when Keystore key exists", rescued is VaultEnvelopeEngine.UnlockOutcome.Success)
        assertArrayEquals(legacyDecoyDek, (rescued as VaultEnvelopeEngine.UnlockOutcome.Success).dek)
        rescued.dek.fill(0)
    }

    @Test
    fun vaultEnvelope_devicePepperTransientErrorThrowsWithoutBurningFailedAttempts() {
        val primaryPw = "Primary_Vault_Pass_2026!"
        val pepper = VaultCryptoPrimitives.randomBytes(32)
        val salt = VaultCryptoPrimitives.randomBytes(16)
        val created = VaultEnvelopeEngine.createNew(
            passwordChars = primaryPw.toCharArray(),
            iterations = 5_000,
            useArgon2id = false,
            primarySaltOverride = salt,
            devicePepper = pepper,
            autoWipeThreshold = 1,
        )
        assertThrows(VaultEnvelopeEngine.DevicePepperUnavailableException::class.java) {
            VaultEnvelopeEngine.unlockWithPassword(
                envelope = created.envelope,
                passwordChars = primaryPw.toCharArray(),
                nowMs = 5_000L,
                nowElapsedMs = 5_000L,
                bootCount = 1,
                devicePepperResultForSalt = {
                    com.deniscerri.ytdl.vault.crypto.VaultDevicePepper.PepperResult.TransientError(
                        IllegalStateException("Keystore locked")
                    )
                },
            )
        }
        assertEquals(0, created.envelope.failedAttempts)
    }

    @Test
    fun vaultEnvelope_legacyV2HkdfDecoySurvivesPrimaryUpgradeToV3AndCanRotate() {
        val primaryPw = "Primary_Legacy_Pass_2026!"
        val decoyPw = "Decoy_Legacy_Pass_2026!#"
        val newPrimaryPw = "Primary_Upgraded_2026!@#"
        val rotatedDecoyPw = "Decoy_Rotated_Pass_2026!"

        // Build a genuine legacy v2 envelope with both Primary & Decoy HKDF-wrapped DEKs
        val primaryDek = VaultCryptoPrimitives.randomBytes(32)
        val decoyDek = VaultCryptoPrimitives.randomBytes(32)
        val pSalt = VaultCryptoPrimitives.randomBytes(16)
        val dSalt = VaultCryptoPrimitives.randomBytes(16)
        fun legacyAuthAndKek(pw: String, s: ByteArray): Pair<ByteArray, ByteArray> {
            val raw = VaultCryptoPrimitives.pbkdf2HmacSha256(pw.toCharArray(), s, 5_000)
            val auth = VaultCryptoPrimitives.hkdfSha256(raw, s, "ytdlnis-vault-auth-v1")
            val kek = VaultCryptoPrimitives.hkdfSha256(raw, s, "ytdlnis-vault-kek-v1")
            raw.fill(0)
            return auth to kek
        }
        val (pAuth, pKek) = legacyAuthAndKek(primaryPw, pSalt)
        val (dAuth, dKek) = legacyAuthAndKek(decoyPw, dSalt)
        val pIv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val dIv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val pCt = VaultCryptoPrimitives.encryptGcm(pKek, pIv, primaryDek, "ytdlnis-vault-dek-v1".toByteArray(Charsets.UTF_8))
        val dCt = VaultCryptoPrimitives.encryptGcm(dKek, dIv, decoyDek, "ytdlnis-vault-decoy-dek-v1".toByteArray(Charsets.UTF_8))
        val kp = VaultIngestSeal.generateKeyPair()

        val legacyEnv = VaultEnvelope(
            version = 2,
            kdfAlgorithm = VaultEnvelope.KDF_PBKDF2,
            kdfIterations = 5_000,
            slots = emptyList(),
            vaultSaltB64 = VaultCryptoPrimitives.encodeBase64(pSalt),
            masterPasswordHashB64 = VaultCryptoPrimitives.encodeBase64(pAuth),
            wrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(pIv),
            wrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(pCt),
            decoyConfigured = true,
            decoySaltB64 = VaultCryptoPrimitives.encodeBase64(dSalt),
            decoyPasswordHashB64 = VaultCryptoPrimitives.encodeBase64(dAuth),
            decoyWrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(dIv),
            decoyWrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(dCt),
            ingestPublicKeyB64 = VaultCryptoPrimitives.encodeBase64(kp.publicKeyDer),
            ingestPrivateKeySaltB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(16)),
            ingestPrivateKeyIvB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(12)),
            ingestPrivateKeyCtB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(48)),
        )

        // Upgrade Primary to v3 (rewrapPrimaryPassword must carry legacyHkdfDecoy = true on decoy slot!)
        val upgraded = VaultEnvelopeEngine.rewrapPrimaryPassword(
            envelope = legacyEnv,
            currentDek = primaryDek,
            newPasswordChars = newPrimaryPw.toCharArray(),
            primarySlotIndex = 0,
            upgradeToArgon2 = false,
        )
        assertEquals(VaultEnvelope.CURRENT_VERSION, upgraded.version)
        assertTrue(upgraded.slots[1].legacyHkdfDecoy)

        // Round-trip JSON serialization must preserve legacyHkdfDecoy ("lh")
        val reloaded = VaultEnvelope.fromJsonString(upgraded.toJsonString())
        assertTrue(reloaded.slots[1].legacyHkdfDecoy)

        // Legacy Decoy MUST still unlock the exact same decoyDek!
        val decoyRes = VaultEnvelopeEngine.unlockWithPassword(
            envelope = reloaded,
            passwordChars = decoyPw.toCharArray(),
            nowMs = 1_000L,
            nowElapsedMs = 1_000L,
            bootCount = 1,
        ) as VaultEnvelopeEngine.UnlockOutcome.Success
        assertTrue(decoyRes.isDecoy)
        assertArrayEquals(decoyDek, decoyRes.dek)

        // Collision check (VA-H19) detects Decoy password without mutating failedAttempts
        assertTrue(
            VaultEnvelopeEngine.matchesOppositeSlotReadOnly(
                envelope = reloaded,
                candidatePasswordChars = decoyPw.toCharArray(),
                expectedOtherIsDecoy = true,
            )
        )
        assertFalse(
            VaultEnvelopeEngine.matchesOppositeSlotReadOnly(
                envelope = reloaded,
                candidatePasswordChars = "Unrelated_Pass_2026!@#45".toCharArray(),
                expectedOtherIsDecoy = true,
            )
        )

        // Rotating Decoy upgrades the slot to standard v3 (legacyHkdfDecoy = false) and preserves decoyDek
        val rotated = VaultEnvelopeEngine.rewrapDecoyPassword(
            envelope = reloaded,
            currentDecoyDek = decoyRes.dek,
            newPasswordChars = rotatedDecoyPw.toCharArray(),
            decoySlotIndex = decoyRes.matchedSlotIndex,
        )
        decoyRes.dek.fill(0)
        assertFalse(rotated.slots[1].legacyHkdfDecoy)
        val afterRotate = VaultEnvelopeEngine.unlockWithPassword(
            envelope = rotated,
            passwordChars = rotatedDecoyPw.toCharArray(),
            nowMs = 2_000L,
            nowElapsedMs = 2_000L,
            bootCount = 1,
        ) as VaultEnvelopeEngine.UnlockOutcome.Success
        assertArrayEquals(decoyDek, afterRotate.dek)
        afterRotate.dek.fill(0)
    }

    @Test
    fun vaultEnvelope_rebootSafeCooldownPreservesTargetImmutableAndBlocksClockJump() {
        val h24 = 24L * 60L * 60L * 1000L
        val h23 = 23L * 60L * 60L * 1000L
        val t0Wall = 1_700_000_000_000L
        val t0Elapsed = 10_000L
        val created = VaultEnvelopeEngine.createNew(
            passwordChars = "Primary_Vault_Pass_2026!".toCharArray(),
            iterations = 5_000,
            useArgon2id = false,
        )
        val scheduled = created.envelope.copy(
            pendingResetAtMs = t0Wall + h24,
            pendingResetScheduledAtMs = t0Wall,
            pendingResetUntilElapsedMs = t0Elapsed + h24,
            pendingResetBootCount = 1,
            pendingResetAccumulatedUptimeMs = 0L,
        )

        // Checkpoint after 23 hours on boot 1
        val after23h = scheduled.checkpointWipes(
            wall = t0Wall + h23,
            elapsed = t0Elapsed + h23,
            boot = 1,
        )
        // Target & scheduled timestamps remain IMMUTABLE across checkpoints (VA-H16)
        assertEquals(scheduled.pendingResetAtMs, after23h.pendingResetAtMs)
        assertEquals(scheduled.pendingResetScheduledAtMs, after23h.pendingResetScheduledAtMs)
        assertEquals(h23, after23h.pendingResetAccumulatedUptimeMs)

        // Reboot to boot 2 with normal clock (+5 min) -> ~55 min left (NOT reset back to 24h!)
        val m5 = 5L * 60L * 1000L
        val remAfterReboot = VaultEnvelope.computeMonotonicRemainingMs(
            targetWallMs = after23h.pendingResetAtMs,
            scheduledWallMs = after23h.pendingResetScheduledAtMs,
            targetElapsedMs = after23h.pendingResetUntilElapsedMs,
            savedBootCount = after23h.pendingResetBootCount,
            nowWallMs = t0Wall + h23 + m5,
            nowElapsedMs = m5,
            currentBootCount = 2,
            accumulatedUptimeMs = after23h.pendingResetAccumulatedUptimeMs,
        )
        assertEquals(h24 - h23 - m5, remAfterReboot)

        // Attacker reboots immediately at t=0 with +25h manual clock jump -> MUST STILL BE BLOCKED for ~24h!
        val remClockJump = VaultEnvelope.computeMonotonicRemainingMs(
            targetWallMs = scheduled.pendingResetAtMs,
            scheduledWallMs = scheduled.pendingResetScheduledAtMs,
            targetElapsedMs = scheduled.pendingResetUntilElapsedMs,
            savedBootCount = scheduled.pendingResetBootCount,
            nowWallMs = t0Wall + h24 + 3_600_000L,
            nowElapsedMs = 30_000L,
            currentBootCount = 2,
            accumulatedUptimeMs = 0L,
        )
        assertEquals(h24 - 30_000L, remClockJump)
    }

    @Test
    fun vaultStreamIndex_zeroByteEbmlTimestampHlsBaseNormalizationAndLargeTableDecimation() {
        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        // 1) 0-byte EBML uint E7 80 represents timestamp 0 (VA-H12)
        val init = hex("1a45dfa3801853806701ffffffffffffff")
        val c0 = hex("1f43b67582e780") // Cluster with 0-byte Timecode (0ms)
        val c1 = hex("1f43b67584e7821388") // Cluster at 5000ms
        val mkvIdx = streamIndex(init + c0 + c1)
        assertTrue("0-byte EBML timestamp 0 must parse cleanly", mkvIdx != null)
        assertArrayEquals(longArrayOf(0L, 5_000_000L), mkvIdx!!.timesUs)

        // 2) Non-zero initial HLS PTS normalized by subtracting baseTimeUs (VA-H12)
        val hlsStart = hex("1f43b67585e7830186a0") // 100_000ms
        val hlsNext = hex("1f43b67585e783019a28") // 105_000ms
        val hlsIdx = streamIndex(init + hlsStart + hlsNext)!!
        assertArrayEquals(longArrayOf(0L, 5_000_000L), hlsIdx.timesUs)

        // 3) >20,000 clusters decimates cleanly instead of returning null (VA-H12)
        val out = ByteArrayOutputStream()
        out.write(init)
        for (i in 0 until 21_000) {
            val tMs = i * 1000
            out.write(
                byteArrayOf(
                    0x1F, 0x43, 0xB6.toByte(), 0x75, // Cluster ID
                    0x86.toByte(), // size = 6 bytes
                    0xE7.toByte(), 0x84.toByte(), // Timecode 4-byte uint
                    ((tMs ushr 24) and 0xFF).toByte(),
                    ((tMs ushr 16) and 0xFF).toByte(),
                    ((tMs ushr 8) and 0xFF).toByte(),
                    (tMs and 0xFF).toByte(),
                )
            )
        }
        val bigIdx = streamIndex(out.toByteArray())
        assertTrue("Large >20k cluster stream must decimate instead of returning null", bigIdx != null)
        assertTrue("Decimated table must stay bounded <= 20,000", bigIdx!!.timesUs.size in 10_000..20_000)
        assertEquals(0L, bigIdx.timesUs.first())
    }

    @Test
    fun vaultTheftDetector_vectorVelocityRejectsOscillationButCatchesDirectionalYank() {
        var triggers = 0
        val detector = VaultTheftDetector(
            sensorManager = null,
            mainHandler = null,
            onSnatchDetected = { triggers++ },
            lockSessionOnSnatch = false,
        )
        detector.startForTest(VaultTheftSensitivity.BALANCED, nowMs = 1_000L)

        // Oscillatory +/-24 m/s^2 vehicle bump / jogging cancels vector velocity -> MUST NOT lock (VA-M15)
        detector.onLinearAccelSample(ax = 24f, ay = 0f, az = 0f, now = 2_000L)
        detector.onLinearAccelSample(ax = -24f, ay = 0f, az = 0f, now = 2_020L)
        detector.onLinearAccelSample(ax = 24f, ay = 0f, az = 0f, now = 2_040L)
        detector.onLinearAccelSample(ax = -24f, ay = 0f, az = 0f, now = 2_060L)
        detector.onGyroSample(gx = 4.5f, gy = 1.5f, gz = 0.2f, now = 2_100L)
        assertEquals("Oscillatory vibration must cancel net vector delta-v", 0, triggers)

        // Sustained unidirectional yank + 3D twist -> MUST trigger!
        detector.onLinearAccelSample(ax = 22f, ay = 4f, az = 0f, now = 4_000L)
        detector.onLinearAccelSample(ax = 24f, ay = 5f, az = 0f, now = 4_020L)
        detector.onLinearAccelSample(ax = 25f, ay = 4f, az = 0f, now = 4_040L)
        detector.onLinearAccelSample(ax = 23f, ay = 4f, az = 0f, now = 4_060L)
        detector.onGyroSample(gx = 4.5f, gy = 1.5f, gz = 0.2f, now = 4_120L)
        assertEquals("Directional snatch yank must trigger theft lock", 1, triggers)
    }

    @Test
    fun vaultHardening_zeroByteCipherRejection_strictIngestLabel_stealthPinHeuristic_andSingleUseLease() {
        // 1) VA-L01: 0-byte non-streaming payload rejected cleanly
        val rootKey = VaultCryptoPrimitives.randomBytes(32)
        val outFile = File(tempFolder.root, "empty.video.enc")
        assertThrows(IllegalArgumentException::class.java) {
            VaultFileCipher.encryptStream(
                input = ByteArrayInputStream(ByteArray(0)),
                plaintextLength = 0L,
                outputFile = outFile,
                rootKey = rootKey,
                uuid = "11111111-2222-4333-8444-555555555555",
            )
        }

        // 2) VA-H18: VaultIngestSeal.unsealSecret rejects wrong UUID label by default
        val kp = VaultIngestSeal.generateKeyPair()
        val secret = VaultCryptoPrimitives.randomBytes(32)
        val labelA = VaultIngestSeal.contextLabel("item", "11111111-2222-4333-8444-555555555555")
        val labelB = VaultIngestSeal.contextLabel("item", "22222222-2222-4333-8444-555555555555")
        val sealed = VaultIngestSeal.sealSecret(kp.publicKeyDer, secret, labelA)
        assertThrows(Throwable::class.java) {
            VaultIngestSeal.unsealSecret(kp.privateKeyDer, sealed, labelB)
        }
        val unsealed = VaultIngestSeal.unsealSecret(kp.privateKeyDer, sealed, labelA)
        assertArrayEquals(secret, unsealed)

        // 3) VA-H05: Stealth PIN syntax heuristic distinguishes PINs from ordinary words
        assertTrue(VaultRepository.looksLikeStealthPin("1234"))
        assertTrue(VaultRepository.looksLikeStealthPin("*#9988#"))
        assertFalse(VaultRepository.looksLikeStealthPin("lofi"))
        assertFalse(VaultRepository.looksLikeStealthPin("music2026"))

        // 4) VA-M13: LeaseToken double-close is strictly idempotent
        VaultSessionManager.lockAndZeroize()
        val gen = VaultSessionManager.generation()
        VaultSessionManager.unlockWithKey(VaultCryptoPrimitives.randomBytes(32), expectedGeneration = gen)
        val snap = VaultSessionManager.snapshotOrNull()!!
        val t1 = snap.acquireLeaseToken()!!
        val t2 = snap.acquireLeaseToken()!!
        t1.close()
        t1.close() // duplicate close must NOT decrement t2's lease!
        assertEquals(1, snap.inUseCount)
        t2.close()
        assertEquals(0, snap.inUseCount)
        snap.close()
        VaultSessionManager.lockAndZeroize()
    }

    @Test
    fun wave1_wipeMarkerOrdering_restartableInterruptedFinalization_andReplacementVaultProtection() {
        val dir = tempFolder.newFolder("wipe_marker_order")
        val marker = File(dir, "vault_cleanup_pending.marker")
        val genFile = File(dir, "vault_generation")
        val envFile = File(dir, "vault_envelope.bin")
        val legacyEnvFile = File(dir, "vault_envelope.json")

        // 1. Fresh wipe (no marker) is authorized
        genFile.writeText("gen-old-uuid")
        assertTrue(VaultStorage.isWipeMarkerAuthorized(marker, genFile, envFile, legacyEnvFile))

        // 2. Normal retry (marker matches genFile) is authorized
        marker.writeText("gen-old-uuid")
        assertTrue(VaultStorage.isWipeMarkerAuthorized(marker, genFile, envFile, legacyEnvFile))

        // 3. Replacement vault safety: old marker + NEW genFile MUST be rejected!
        genFile.writeText("gen-replacement-uuid")
        assertFalse(
            "Old marker must NEVER target a replacement vault with a new generation",
            VaultStorage.isWipeMarkerAuthorized(marker, genFile, envFile, legacyEnvFile),
        )

        // 4. Interrupted finalization (CRIT-03): marker present, genFile already deleted, NO envelope -> restartable!
        genFile.delete()
        assertTrue(
            "Interrupted wipe with deleted genFile and no replacement envelope must be restartable",
            VaultStorage.isWipeMarkerAuthorized(marker, genFile, envFile, legacyEnvFile),
        )

        // 5. Interrupted marker with an existing replacement envelope -> MUST be rejected!
        envFile.writeBytes(byteArrayOf(1, 2, 3))
        assertFalse(
            "Orphan marker must NEVER authorize wiping when a replacement envelope exists",
            VaultStorage.isWipeMarkerAuthorized(marker, genFile, envFile, legacyEnvFile),
        )
        envFile.delete()

        // 6. finalizeWipeMarkers deletes marker FIRST and genFile SECOND
        genFile.writeText("gen-final-uuid")
        marker.writeText("gen-final-uuid")
        assertTrue(VaultStorage.finalizeWipeMarkers(marker, genFile))
        assertFalse(marker.exists())
        assertFalse(genFile.exists())
    }

    @Test
    fun wave1_trimMemoryLockDeferral_boundedOverlayLeaseExpiry_andLinkedCbPredicate() {
        val origClock = VaultSessionManager.elapsedRealtimeProvider
        var nowMs = 10_000L
        var linkedCbActive = false
        try {
            VaultSessionManager.lockAndZeroize()
            VaultSessionManager.elapsedRealtimeProvider = { nowMs }
            VaultSessionManager.setLinkedCbSessionPredicate { linkedCbActive }

            // Locked -> never defers
            assertFalse(VaultSessionManager.shouldDeferTrimMemoryLock())

            val gen = VaultSessionManager.generation()
            VaultSessionManager.unlockWithKey(VaultCryptoPrimitives.randomBytes(32), expectedGeneration = gen)

            // Ordinary unlocked state -> MUST lock on TRIM_MEMORY_UI_HIDDEN (defer == false)
            assertFalse(VaultSessionManager.shouldDeferTrimMemoryLock())

            // Active bounded external overlay lease defers strictly until expiry
            val token = VaultSessionManager.acquireExternalOverlayLease(durationMs = 5_000L)
            assertTrue(VaultSessionManager.shouldDeferTrimMemoryLock())
            nowMs += 4_999L
            assertTrue(VaultSessionManager.shouldDeferTrimMemoryLock())
            nowMs += 1L
            assertFalse("Expired overlay lease must NOT defer lock", VaultSessionManager.shouldDeferTrimMemoryLock())
            VaultSessionManager.releaseExternalOverlayLease(token)

            // Early release immediately stops deferring
            val token2 = VaultSessionManager.acquireExternalOverlayLease(durationMs = 30_000L)
            assertTrue(VaultSessionManager.shouldDeferTrimMemoryLock())
            VaultSessionManager.releaseExternalOverlayLease(token2)
            assertFalse(VaultSessionManager.shouldDeferTrimMemoryLock())

            // Linked CB predicate defers only while unlocked and predicate is true
            linkedCbActive = true
            assertTrue(VaultSessionManager.shouldDeferTrimMemoryLock())
            VaultSessionManager.lockAndZeroize()
            assertFalse("Lock must clear deferral even if predicate stays true", VaultSessionManager.shouldDeferTrimMemoryLock())
        } finally {
            VaultSessionManager.lockAndZeroize()
            VaultSessionManager.setLinkedCbSessionPredicate(null)
            VaultSessionManager.elapsedRealtimeProvider = origClock
        }
    }

    @Test
    fun wave1_failedDownloadPreservesCbIsolation_andEncryptStreamAdmissionBlocksPostWipeResurrection() {
        // 1. MED-10 -> HIGH: VaultFailedDownload preserves isolateFromMainAppSession across JSON round-trip
        val cbFailed = VaultFailedDownload(
            id = "cb-fail-1",
            url = "https://example.test/private-video",
            title = "Private",
            isolateFromMainAppSession = true,
        )
        val parsedCb = VaultFailedDownload.fromJsonString(cbFailed.toJsonString())
        assertTrue(parsedCb.isolateFromMainAppSession)

        val legacyJson = """{"id":"old-1","url":"https://example.test/v","title":"Old"}"""
        assertFalse(VaultFailedDownload.fromJsonString(legacyJson).isolateFromMainAppSession)

        // 2. HIGH-02: VaultFileCipher commit admission rejection deletes staging file & leaves ZERO .video.enc
        val itemsDir = tempFolder.newFolder("post_wipe_guard")
        val outFile = File(itemsDir, "deadbeef.video.enc")
        val rootKey = VaultCryptoPrimitives.randomBytes(32)
        assertThrows(java.io.IOException::class.java) {
            VaultFileCipher.encryptStream(
                input = ByteArrayInputStream("video-payload-bytes".toByteArray()),
                plaintextLength = VaultFileCipher.UNKNOWN_LENGTH,
                outputFile = outFile,
                rootKey = rootKey,
                uuid = "deadbeef",
                commitFile = { _, _ -> false },
            )
        }
        assertFalse("Rejected commit must NEVER leave .video.enc on disk", outFile.exists())
        assertTrue(
            "Rejected commit must clean up .writing staging files",
            itemsDir.listFiles().orEmpty().none { it.name.endsWith(".writing") },
        )

        // 3. prepareParent rejection stops before creating any directory
        val blockedDir = File(tempFolder.root, "must_not_be_created")
        assertThrows(java.io.IOException::class.java) {
            VaultFileCipher.encryptStream(
                input = ByteArrayInputStream("abc".toByteArray()),
                plaintextLength = VaultFileCipher.UNKNOWN_LENGTH,
                outputFile = File(blockedDir, "x.video.enc"),
                rootKey = rootKey,
                uuid = "x",
                prepareParent = { false },
            )
        }
        assertFalse("Rejected prepareParent must not create vault items dir", blockedDir.exists())
    }

    @Test
    fun wave3_uriExportPostPublishJournalFailureNeverDeletesUserFile_andWaitingForWifiStopsSpin() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 71).toByte() } }
        try {
            // 1. HIGH-03: publishUri() succeeds, then persistRecordImpl(PUBLISHED) throws ->
            //    deleteUri() MUST NOT be called AND ExportJournalException MUST be thrown so
            //    caller retains encrypted vault source.
            val cleanupDir = tempFolder.newFolder("wave3_uri_export")
            var deleteCalled = false
            var persistCalls = 0
            assertThrows(VaultRepository.ExportJournalException::class.java) {
                VaultRepository.executeUriExport(
                    cleanupDir = cleanupDir,
                    contentUri = "content://com.android.externalstorage.documents/document/primary%3AExport%2Fvid.mp4",
                    expectedBytes = 4096L,
                    isCancelled = { false },
                    writePayload = {},
                    publishUri = {},
                    deleteUri = {
                        deleteCalled = true
                        true
                    },
                    persistRecordImpl = { dir, rec ->
                        persistCalls++
                        if (rec.phase == VaultRepository.EXPORT_PHASE_PUBLISHED) {
                            throw java.io.IOException("Simulated disk full after publish")
                        }
                        VaultRepository.persistExportTempRecord(dir, rec)
                    },
                )
            }
            assertFalse("Already-published URI MUST NEVER be deleted when PUBLISHED journal write fails", deleteCalled)
            assertEquals(2, persistCalls)
            // Recovery conservatively preserves when provider reports ALREADY_PUBLISHED (e.g. matching expectedBytes)
            val recovery = VaultRepository.cleanupInterruptedExportTempsInDirDetailed(
                cleanupDir = cleanupDir,
                deleteUri = { _, expected ->
                    assertEquals(4096L, expected)
                    VaultRepository.UriCleanupOutcome.ALREADY_PUBLISHED
                },
            )
            assertEquals(1, recovery.preservedPublished)
            assertEquals(0, recovery.cleaned)
        } finally {
            codec.testWrapKeyProvider = null
        }

        // 2. CRIT-07: VaultDownloadStatus.WAITING_FOR_WIFI is excluded from claiming & hasPendingOrActive
        val queue = com.deniscerri.ytdl.vault.download.VaultDownloadQueue
        try {
            queue.clearInMemoryState()
            val item = com.deniscerri.ytdl.database.models.DownloadItem(
                id = 0L,
                url = "https://example.test/watch?v=abc",
                title = "Observe video",
                author = "",
                thumb = "",
                duration = "",
                type = com.deniscerri.ytdl.database.enums.DownloadType.video,
                format = com.deniscerri.ytdl.database.models.Format(),
                container = "mkv",
                downloadSections = "",
                allFormats = mutableListOf(),
                downloadPath = "",
                website = "example.test",
                downloadSize = "",
                playlistTitle = "",
                audioPreferences = com.deniscerri.ytdl.database.models.AudioPreferences(),
                videoPreferences = com.deniscerri.ytdl.database.models.VideoPreferences(),
                extraCommands = "",
                customFileNameTemplate = "",
                SaveThumb = false,
                status = "Queued",
                downloadStartTime = 0L,
                logID = null,
                incognito = true,
                vaultMode = true,
            )
            queue.seedJobForTest(
                com.deniscerri.ytdl.vault.download.VaultDownloadJob(
                    jobUuid = "wifi-wait-1",
                    item = item,
                    originalDownloadPath = "",
                    status = com.deniscerri.ytdl.vault.download.VaultDownloadStatus.QUEUED,
                    observeSourceId = 42L,
                )
            )
            assertTrue(queue.hasPendingOrActive())
            val claimed = queue.claimNextJobs(2)
            assertEquals(1, claimed.size)
            queue.markWaitingForWifi("wifi-wait-1", "Waiting for Home Wi-Fi")
            assertFalse("WAITING_FOR_WIFI must not keep worker spinning", queue.hasPendingOrActive())
            assertTrue("WAITING_FOR_WIFI must not be re-claimed", queue.claimNextJobs(2).isEmpty())
            assertEquals(
                com.deniscerri.ytdl.vault.download.VaultDownloadStatus.WAITING_FOR_WIFI,
                queue.jobs.value.single().status,
            )
        } finally {
            queue.clearInMemoryState()
        }

        // 3. HIGH-10: Direct-to-Vault / CB / Observe items (fromDownloadHistory=false) NEVER
        //    reinsert private sourceUrl/thumbUrl into public Room history on export.
        val directVaultMeta = VaultItemMeta(
            id = "direct-1",
            title = "Private Clip",
            originalFileName = "private.mp4",
            durationMs = 10_000L,
            filesizeBytes = 1_000L,
            width = 1920,
            height = 1080,
            mimeType = "video/mp4",
            dateAddedMs = 1L,
            sourceUrl = "https://private.example/watch?v=secret",
            thumbUrl = "https://private.example/thumb.jpg",
            fromDownloadHistory = false,
        )
        assertFalse(
            "Direct-to-vault download must NOT restore into public Room history",
            VaultRepository.shouldRestoreToDownloadHistory(directVaultMeta, "/storage/emulated/0/Download/YTDLnis/Video/private.mp4"),
        )
        assertTrue(
            "Genuine Flow B history import SHOULD restore into Downloads History",
            VaultRepository.shouldRestoreToDownloadHistory(directVaultMeta.copy(fromDownloadHistory = true), "/storage/emulated/0/Download/YTDLnis/Video/private.mp4"),
        )
    }

    @Test
    fun vaultFailedDownload_preservesRetryChoicesAndDefaultsSafelyOnLegacyJson() {
        val full = VaultFailedDownload(
            id = "fail-full-1",
            url = "https://www.youtube.com/watch?v=ElZfdU54Cp8",
            title = "Test",
            container = "mkv",
            removeAudio = false,
            audioFormatIds = listOf("251", "140"),
            observeSourceId = 77L,
            observeDedupToken = "vh:deadbeef",
            forceUseCookies = true,
            isolateFromMainAppSession = true,
            useOutsideAppCookies = true,
        )
        val roundTripped = VaultFailedDownload.fromJsonString(full.toJsonString())
        assertEquals(listOf("251", "140"), roundTripped.audioFormatIds)
        assertEquals(77L, roundTripped.observeSourceId)
        assertEquals("vh:deadbeef", roundTripped.observeDedupToken)
        assertTrue(roundTripped.forceUseCookies)
        assertTrue(roundTripped.isolateFromMainAppSession)
        assertTrue(roundTripped.useOutsideAppCookies)

        val legacyJson = """{"id":"fail-legacy","url":"https://example.com/v","title":"Legacy","isolateFromMainAppSession":true}"""
        val parsedLegacy = VaultFailedDownload.fromJsonString(legacyJson)
        assertTrue(parsedLegacy.isolateFromMainAppSession)
        assertTrue(parsedLegacy.audioFormatIds.isEmpty())
        assertEquals(null, parsedLegacy.observeSourceId)
        assertEquals(null, parsedLegacy.observeDedupToken)
        assertFalse(parsedLegacy.forceUseCookies)
        assertFalse("Legacy failed notices must default useOutsideAppCookies to false", parsedLegacy.useOutsideAppCookies)
    }

    @Test
    fun astraAudit_verifiesAllNineVaultFixes() {
        val codec = com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
        codec.testWrapKeyProvider = { ByteArray(32) { (it + 97).toByte() } }
        val primaryDek = VaultCryptoPrimitives.randomBytes(32)
        val decoyDek = VaultCryptoPrimitives.randomBytes(32)
        try {
            // 1. High #1: Permission-revoked URI export retains NEEDS_ATTENTION record and clears on re-grant
            val expCleanupDir = tempFolder.newFolder("astra_exp_cleanup")
            val revokedTx = java.util.UUID.randomUUID().toString()
            VaultRepository.persistExportTempRecord(
                expCleanupDir,
                VaultRepository.ExportTempRecord(
                    txId = revokedTx,
                    contentUri = "content://com.android.externalstorage.documents/document/primary%3AMovies%2Fsecret.mp4",
                    phase = VaultRepository.EXPORT_PHASE_WRITING,
                ),
            )
            val revokedSummary = VaultRepository.cleanupInterruptedExportTempsInDirDetailed(
                cleanupDir = expCleanupDir,
                deleteUri = { VaultRepository.UriCleanupOutcome.PERMANENTLY_UNAVAILABLE },
            )
            assertEquals(1, revokedSummary.needsUserAttention)
            assertEquals(0, revokedSummary.cleaned)
            assertTrue("Revoked export journal MUST be retained", File(expCleanupDir, "$revokedTx.export.enc").exists())
            val unresolvedList = VaultRepository.listUnresolvedExportCleanupsInDir(expCleanupDir)
            assertEquals(1, unresolvedList.size)
            assertTrue(unresolvedList.first().reason.contains("permission", ignoreCase = true))

            // Once permission is re-granted and file deleted, cleanup resolves and deletes the tracking record
            val resolvedSummary = VaultRepository.cleanupInterruptedExportTempsInDirDetailed(
                cleanupDir = expCleanupDir,
                deleteUri = { VaultRepository.UriCleanupOutcome.DELETED_OR_ABSENT },
            )
            assertEquals(1, resolvedSummary.cleaned)
            assertEquals(0, resolvedSummary.needsUserAttention)
            assertFalse(File(expCleanupDir, "$revokedTx.export.enc").exists())

            // 2. High #2: Enqueue-vs-Wipe generation admission rejects stale jobs after wipe
            val queue = com.deniscerri.ytdl.vault.download.VaultDownloadQueue
            try {
                queue.clearInMemoryState()
                val genBeforeWipe = VaultStorage.wipeGeneration.get()
                val dummyItem = com.deniscerri.ytdl.database.models.DownloadItem(
                    id = 0L, url = "https://example.test/v", title = "V", author = "", thumb = "", duration = "",
                    type = com.deniscerri.ytdl.database.enums.DownloadType.video,
                    format = com.deniscerri.ytdl.database.models.Format(),
                    container = "mkv", downloadSections = "", allFormats = mutableListOf(),
                    downloadPath = "", website = "example.test", downloadSize = "", playlistTitle = "",
                    audioPreferences = com.deniscerri.ytdl.database.models.AudioPreferences(),
                    videoPreferences = com.deniscerri.ytdl.database.models.VideoPreferences(),
                    extraCommands = "", customFileNameTemplate = "", SaveThumb = false,
                    status = "Queued", downloadStartTime = 0L, logID = null, incognito = true, vaultMode = true,
                )
                val staleJob = com.deniscerri.ytdl.vault.download.VaultDownloadJob(
                    jobUuid = "stale-wipe-job",
                    item = dummyItem,
                    originalDownloadPath = "",
                    admittedWipeGeneration = genBeforeWipe,
                )
                // Simulate concurrent wipe incrementing generation BEFORE final queue insert
                VaultStorage.wipeGeneration.incrementAndGet()
                val admitted = queue.admitJobsIfSameGeneration(
                    newJobs = listOf(staleJob),
                    admittedWipeGen = genBeforeWipe,
                    hasPendingCleanup = { false },
                )
                assertFalse("Stale enqueue from pre-wipe generation MUST be rejected", admitted)
                assertTrue("Queue must stay empty after stale admission rejected", queue.jobs.value.isEmpty())

                // 5. Medium #5: Coordinated worker idle exit & follow-up work scheduling
                queue.onWorkerStarted()
                val freshGen = VaultStorage.wipeGeneration.get()
                assertTrue(
                    queue.admitJobsIfSameGeneration(
                        newJobs = listOf(staleJob.copy(jobUuid = "fresh-job", admittedWipeGeneration = freshGen)),
                        admittedWipeGen = freshGen,
                        hasPendingCleanup = { false },
                    )
                )
                assertFalse("Worker must NOT exit while QUEUED job exists", queue.tryExitWorker())
                assertTrue("First follow-up scheduling allowed", queue.shouldScheduleFollowUpWorkLocked())
                assertFalse("Duplicate follow-up scheduling coalesced", queue.shouldScheduleFollowUpWorkLocked())
                queue.dropStaleJob("fresh-job")
                assertTrue("Worker exits cleanly once queue is empty", queue.tryExitWorker())
                assertTrue("After worker idle, next enqueue schedules immediately", queue.shouldScheduleFollowUpWorkLocked())
            } finally {
                queue.clearInMemoryState()
            }

            // 3. High #3: Import source version validation detects modified/replaced files
            val baseSnap = com.deniscerri.ytdl.vault.ingest.VaultImporter.SourceVersionSnapshot(
                fileLength = 10_000L, fileLastModified = 1_700_000_000_000L, uriSize = 10_000L, uriDateModifiedSec = 1_700_000_000L
            )
            assertFalse(com.deniscerri.ytdl.vault.ingest.VaultImporter.hasSourceChanged(baseSnap, baseSnap, 10_000L))
            assertTrue(
                "Changed file length must be detected",
                com.deniscerri.ytdl.vault.ingest.VaultImporter.hasSourceChanged(baseSnap, baseSnap.copy(fileLength = 12_345L), 10_000L)
            )
            assertTrue(
                "Changed lastModified must be detected",
                com.deniscerri.ytdl.vault.ingest.VaultImporter.hasSourceChanged(baseSnap, baseSnap.copy(fileLastModified = 1_700_000_099_000L), 10_000L)
            )
            assertTrue(
                "Changed URI size must be detected",
                com.deniscerri.ytdl.vault.ingest.VaultImporter.hasSourceChanged(baseSnap, baseSnap.copy(uriSize = 99_999L), 10_000L)
            )

            // 4. Medium #4: deleteItemFilesInDir deletes videoFile FIRST and queues durable sidecar cleanup
            val delItemsDir = tempFolder.newFolder("astra_del_items")
            val delCleanupDir = tempFolder.newFolder("astra_del_cleanup")
            val delUuid = java.util.UUID.randomUUID().toString()
            val delVid = VaultStorage.videoFile(delItemsDir, delUuid).apply { writeBytes(ByteArray(256) { 0x11 }) }
            val delMeta = VaultStorage.metaFile(delItemsDir, delUuid).apply { writeBytes(ByteArray(64) { 0x22 }) }
            val delKey = VaultStorage.itemKeyFile(delItemsDir, delUuid).apply { writeBytes(ByteArray(64) { 0x33 }) }
            val vidFail = VaultRepository.deleteItemFilesInDir(
                itemsDir = delItemsDir,
                uuid = delUuid,
                cleanupDir = delCleanupDir,
                deleteVideo = { false }, // simulate open player handle / I/O failure
            )
            assertEquals(VaultRepository.ItemDeleteOutcome.VIDEO_DELETE_FAILED, vidFail)
            assertTrue("Metadata MUST stay intact when video delete fails so no invisible orphan forms", delMeta.exists())
            assertTrue("Item key MUST stay intact when video delete fails", delKey.exists())

            val sidecarFail = VaultRepository.deleteItemFilesInDir(
                itemsDir = delItemsDir,
                uuid = delUuid,
                cleanupDir = delCleanupDir,
                deleteSidecar = { f -> if (f == delMeta) false else f.delete() },
            )
            assertEquals(VaultRepository.ItemDeleteOutcome.PARTIAL_SIDECAR_CLEANUP, sidecarFail)
            assertFalse("Video file was deleted", delVid.exists())
            assertTrue("Leftover sidecar persisted durable pending-delete record", File(delCleanupDir, "$delUuid.del.enc").exists())
            val remainingDeletes = VaultRepository.cleanupPendingItemDeletesInDir(delCleanupDir, delItemsDir)
            assertEquals(0, remainingDeletes)
            assertFalse("Recovery cleaned up leftover metadata sidecar", delMeta.exists())
            assertFalse("Recovery removed pending-delete journal", File(delCleanupDir, "$delUuid.del.enc").exists())

            // 6. Medium #6: Export copy fallback stops immediately when cancelled/locked before publication
            val copyDir = tempFolder.newFolder("astra_copy_export")
            val copyCleanupDir = tempFolder.newFolder("astra_copy_cleanup")
            val copyItemsDir = tempFolder.newFolder("astra_copy_items")
            val copyUuid = java.util.UUID.randomUUID().toString()
            val copyRoot = VaultCryptoPrimitives.randomBytes(32)
            val copyVid = VaultStorage.videoFile(copyItemsDir, copyUuid)
            VaultFileCipher.encryptStream(
                ByteArrayInputStream(ByteArray(160_000) { (it and 0xFF).toByte() }),
                VaultFileCipher.UNKNOWN_LENGTH,
                copyVid,
                copyRoot,
                copyUuid,
            )
            var lockedNow = false
            assertThrows(java.io.IOException::class.java) {
                VaultRepository.executeDirectExportToDir(
                    candidateDir = copyDir,
                    cleanupDir = copyCleanupDir,
                    videoFile = copyVid,
                    itemRoot = copyRoot,
                    uuid = copyUuid,
                    preferredName = "cancel_during_copy.mp4",
                    isCancelled = { lockedNow },
                    onProgress = { _, _ -> },
                    renameImpl = { _, _ ->
                        // Force copy fallback and simulate lock right as copy fallback begins!
                        lockedNow = true
                        false
                    },
                )
            }
            assertEquals("Cancelled fallback copy must leave zero published or temp files", 0, copyDir.listFiles()!!.size)
            assertEquals("Journal cleared cleanly on cancelled fallback copy", 0, copyCleanupDir.listFiles { _, n -> n.endsWith(".export.enc") }!!.size)
            copyRoot.fill(0)

            // 7. Medium #7: Batch export result cleanly separates exported vs failed vs unattempted
            val partialBatch = VaultRepository.VaultBatchExportResult(
                exported = listOf(VaultRepository.RestoredVaultItem("u1", "Clip 1", "Movies", false)),
                failed = listOf(VaultRepository.FailedVaultExportItem("u2", "Clip 2", "No space left")),
                unattemptedCount = 1,
                stoppedByLock = false,
            )
            assertFalse(partialBatch.allSucceeded)
            assertEquals(1, partialBatch.exported.size)
            assertEquals(1, partialBatch.failed.size)
            assertEquals(1, partialBatch.unattemptedCount)

            // 9. Medium #9: Unreadable item diagnostics detect damaged Primary entries while preserving Decoy deniability
            val galDir = tempFolder.newFolder("astra_gallery_diag")
            fun writeKeyAndMeta(uuid: String, dek: ByteArray, writeVideo: Boolean, corruptMeta: Boolean) {
                val seed = VaultCryptoPrimitives.randomBytes(32)
                VaultSidecarCrypto.writeEncryptedFile(
                    VaultStorage.itemKeyFile(galDir, uuid), dek, uuid, VaultSidecarCrypto.PURPOSE_ITEM_KEY, seed
                )
                if (corruptMeta) {
                    VaultStorage.metaFile(galDir, uuid).writeBytes(ByteArray(64) { 0x55 })
                } else {
                    val m = VaultItemMeta(uuid, "Title $uuid", "f.mp4", 1000L, 500L, 1920, 1080, "video/mp4", 10L)
                    VaultSidecarCrypto.writeEncryptedFile(
                        VaultStorage.metaFile(galDir, uuid), seed, uuid, VaultSidecarCrypto.PURPOSE_META, m.toJsonString().toByteArray()
                    )
                }
                if (writeVideo) {
                    VaultStorage.videoFile(galDir, uuid).writeBytes(ByteArray(128) { 0x77 })
                }
                seed.fill(0)
            }
            val goodUuid = java.util.UUID.randomUUID().toString()
            val missingVidUuid = java.util.UUID.randomUUID().toString()
            val corruptMetaUuid = java.util.UUID.randomUUID().toString()
            val decoyUuid = java.util.UUID.randomUUID().toString()
            writeKeyAndMeta(goodUuid, primaryDek, writeVideo = true, corruptMeta = false)
            writeKeyAndMeta(missingVidUuid, primaryDek, writeVideo = false, corruptMeta = false)
            writeKeyAndMeta(corruptMetaUuid, primaryDek, writeVideo = true, corruptMeta = true)
            writeKeyAndMeta(decoyUuid, decoyDek, writeVideo = true, corruptMeta = false)

            // Primary with decoyConfigured=true: finds goodUuid + 2 damaged Primary items, NEVER flags decoyUuid!
            val primaryWithDecoy = VaultRepository.scanGalleryMetadataInDir(
                itemsDir = galDir, dek = primaryDek, isDecoy = false, decoyConfigured = true
            )
            assertEquals(listOf(goodUuid), primaryWithDecoy.items.map { it.meta.id })
            assertEquals(setOf(missingVidUuid, corruptMetaUuid), primaryWithDecoy.unreadableItems.map { it.uuid }.toSet())

            // Primary with decoyConfigured=false: also flags unrecognized-key entry (decoyUuid here simulates damaged key)
            val primaryNoDecoy = VaultRepository.scanGalleryMetadataInDir(
                itemsDir = galDir, dek = primaryDek, isDecoy = false, decoyConfigured = false
            )
            assertEquals(3, primaryNoDecoy.unreadableItems.size)

            // Decoy mode: sees ONLY decoyUuid and ALWAYS reports ZERO unreadable items (plausible deniability!)
            val decoyScan = VaultRepository.scanGalleryMetadataInDir(
                itemsDir = galDir, dek = decoyDek, isDecoy = true, decoyConfigured = true
            )
            assertEquals(listOf(decoyUuid), decoyScan.items.map { it.meta.id })
            assertTrue("Decoy mode must NEVER expose unreadable Primary item counts", decoyScan.unreadableItems.isEmpty())

            // Pending Flow-A `.wrap.enc` (not yet promoted to `.itemkey.enc`) must NEVER fall back
            // to decrypting with `primaryDek` and falsely flagging `"Metadata could not be decrypted or read"`.
            val pendingWrapUuid = java.util.UUID.randomUUID().toString()
            val pendingSeed = VaultCryptoPrimitives.randomBytes(32)
            try {
                val pm = VaultItemMeta(pendingWrapUuid, "Pending Browser Video", "clip.mp4", 60_000L, 4096L, 1280, 720, "video/mp4", 20L)
                VaultSidecarCrypto.writeEncryptedFile(
                    VaultStorage.metaFile(galDir, pendingWrapUuid), pendingSeed, pendingWrapUuid,
                    VaultSidecarCrypto.PURPOSE_META, pm.toJsonString().toByteArray()
                )
                VaultStorage.videoFile(galDir, pendingWrapUuid).writeBytes(ByteArray(128) { 0x33 })
                VaultStorage.wrappedKeyFile(galDir, pendingWrapUuid).writeBytes(ByteArray(64) { 0x44 })
            } finally {
                pendingSeed.fill(0)
            }
            val scanWithPendingWrap = VaultRepository.scanGalleryMetadataInDir(
                itemsDir = galDir, dek = primaryDek, isDecoy = false, decoyConfigured = true
            )
            assertFalse(
                "Pending .wrap.enc item must not be flagged unreadable",
                scanWithPendingWrap.unreadableItems.any { it.uuid == pendingWrapUuid }
            )
        } finally {
            codec.testWrapKeyProvider = null
            primaryDek.fill(0)
            decoyDek.fill(0)
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun media3SeekMapFix_recoversMissingMfraDurationAndPreservesTrackAwareSeekMap() {
        val mfraLike = object : androidx.media3.extractor.TrackAwareSeekMap {
            private val times = longArrayOf(0L, 300_000_000L, 600_000_000L, 985_000_000L)
            private val offsets = longArrayOf(1024L, 30_000_000L, 60_000_000L, 100_000_000L)
            override fun isSeekable(): Boolean = true
            override fun isSeekable(trackId: Int): Boolean = trackId == 1
            override fun getDurationUs(): Long = androidx.media3.common.C.TIME_UNSET
            override fun getSeekPoints(timeUs: Long): androidx.media3.extractor.SeekMap.SeekPoints =
                getSeekPoints(timeUs, 1)
            override fun getSeekPoints(timeUs: Long, trackId: Int): androidx.media3.extractor.SeekMap.SeekPoints {
                val idx = times.indexOfLast { it <= timeUs }.coerceAtLeast(0)
                return androidx.media3.extractor.SeekMap.SeekPoints(
                    androidx.media3.extractor.SeekPoint(times[idx], offsets[idx])
                )
            }
        }

        // With Vault metadata duration (16m29s = 989s) > last fragment start (985s)
        val wrappedWithMeta = com.deniscerri.ytdl.util.Media3SeekMapFix.fixSeekableDurationIfMissing(
            mfraLike,
            fallbackMetaDurationMs = 989_000L,
        )
        assertTrue(wrappedWithMeta is androidx.media3.extractor.TrackAwareSeekMap)
        assertTrue(wrappedWithMeta.isSeekable)
        assertEquals(989_000_000L, wrappedWithMeta.durationUs)
        assertTrue((wrappedWithMeta as androidx.media3.extractor.TrackAwareSeekMap).isSeekable(1))
        assertEquals(60_000_000L, wrappedWithMeta.getSeekPoints(650_000_000L, 1).first.position)

        // Without metadata (e.g. exported fMP4 in external VideoPlayerActivity): recovers 985s from mfra
        val wrappedNoMeta = com.deniscerri.ytdl.util.Media3SeekMapFix.fixSeekableDurationIfMissing(mfraLike)
        assertEquals(985_000_000L, wrappedNoMeta.durationUs)

        // Unseekable map stays untouched
        val unseekable = androidx.media3.extractor.SeekMap.Unseekable(androidx.media3.common.C.TIME_UNSET)
        assertEquals(unseekable, com.deniscerri.ytdl.util.Media3SeekMapFix.fixSeekableDurationIfMissing(unseekable))
    }

    @Test
    fun mediaInfoInspector_pureFormattersAndBFrameFpsEstimation() {
        // B-frame reordered 30 fps timestamps (microseconds)
        val pts30 = longArrayOf(0L, 100_000L, 33_333L, 66_667L, 200_000L, 133_333L, 166_667L, 233_333L, 266_667L)
        val est30 = com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.estimateFrameRateFromTimestampsUs(pts30)
        assertTrue("Expected ~30 fps, got $est30", est30 != null && kotlin.math.abs(est30 - 30.0) < 0.2)
        assertEquals("30 fps", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatFrameRate(est30))

        // 23.976 fps
        assertEquals("23.98 fps", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatFrameRate(23.976))

        // Aspect ratios including 852x480 (16:9)
        assertEquals("16:9", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatAspectRatio(852, 480))
        assertEquals("16:9", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatAspectRatio(1920, 1080))
        assertEquals("9:16", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatAspectRatio(1080, 1920))
        assertEquals("4:3", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatAspectRatio(1440, 1080))

        // Container magic detection (including 64-byte WebM EBML header with DocType at bytes 24..28)
        val mkvMagic = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0, 0, 0, 0)
        assertEquals("Matroska (MKV)", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.detectContainerFromMagic(mkvMagic, 8))
        val webmMagic = ByteArray(64).apply {
            this[0] = 0x1A; this[1] = 0x45; this[2] = 0xDF.toByte(); this[3] = 0xA3.toByte()
            this[24] = 'w'.code.toByte(); this[25] = 'e'.code.toByte()
            this[26] = 'b'.code.toByte(); this[27] = 'm'.code.toByte()
        }
        assertEquals("WebM", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.detectContainerFromMagic(webmMagic, 64))
        val mp4Magic = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        assertEquals("MP4", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.detectContainerFromMagic(mp4Magic, 8))

        // Codec labels (platform profile ints & RFC 6381 codec strings from Media3 extractors)
        assertEquals("H.264 (MPEG-4 AVC) · High", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatVideoCodecLabel("video/avc", null, 8))
        assertEquals("H.264 (MPEG-4 AVC) · High", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatVideoCodecLabel("video/avc", "avc1.640028", -1))
        assertEquals("H.265 (HEVC) · Main 10", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatVideoCodecLabel("video/hevc", "hvc1.2.4.L120", -1))
        assertEquals("AV1 (AOMedia)", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatVideoCodecLabel("video/av01", null, -1))
        assertEquals("AV1 (AOMedia) · Main · 8-bit", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatVideoCodecLabel("video/av01", "av01.0.08M.08", -1))
        assertEquals("AV1 (AOMedia) · Main · 10-bit", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatVideoCodecLabel("video/av01", "av01.0.08M.10", -1))

        // Metadata date / year formatting (e.g., yt-dlp YYYYMMDD -> human-readable Date)
        val parsedCompact = com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatMetadataDateOrYear("20261015")
        assertEquals("Date", parsedCompact?.first)
        assertTrue("Expected formatted 2026 date, got ${parsedCompact?.second}", parsedCompact?.second?.contains("2026") == true && parsedCompact.second.contains("15"))
        val parsedIso = com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatMetadataDateOrYear("2026-10-15")
        assertEquals("Date", parsedIso?.first)
        assertEquals(parsedCompact?.second, parsedIso?.second)
        assertEquals("Year" to "2026", com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatMetadataDateOrYear("2026"))
        assertNull(com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.formatMetadataDateOrYear("   "))
    }

    @Test
    fun equalizer_biquadResponseSoftLimiterBalanceAndSerialization() {
        val flat = com.deniscerri.ytdl.playback.audio.EqualizerState(enabled = true)
        for (hz in com.deniscerri.ytdl.playback.audio.EqualizerDefaults.BAND_FREQUENCIES_HZ) {
            val db = com.deniscerri.ytdl.playback.audio.BiquadCoeffs.totalResponseDb(flat, hz.toDouble())
            assertTrue("Expected ~0 dB flat response at $hz Hz, got $db", kotlin.math.abs(db) < 0.01)
        }
        val flatRms = com.deniscerri.ytdl.playback.audio.EqualizerDspChain.measureToneRms(flat, 1000.0, amplitude = 0.25)
        val expectedSineRms = 0.25 / kotlin.math.sqrt(2.0)
        assertTrue("Flat RMS $flatRms should match $expectedSineRms", kotlin.math.abs(flatRms - expectedSineRms) < 0.002)

        // +6 dB boost at 62 Hz (band 1) should roughly double 62 Hz amplitude while leaving 8 kHz ~flat
        val bassBoosted = flat.copy(
            bandGainsDb = listOf(0f, 6f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        )
        val boosted62Rms = com.deniscerri.ytdl.playback.audio.EqualizerDspChain.measureToneRms(bassBoosted, 62.0, amplitude = 0.20)
        val ref62Rms = 0.20 / kotlin.math.sqrt(2.0)
        val ratio62 = boosted62Rms / ref62Rms
        assertTrue("Expected ~2.0x (+6 dB) at 62 Hz, got $ratio62", ratio62 in 1.85..2.15)
        val unaffected8kRms = com.deniscerri.ytdl.playback.audio.EqualizerDspChain.measureToneRms(bassBoosted, 8000.0, amplitude = 0.20)
        assertTrue("Expected ~1.0x at 8 kHz, got ${unaffected8kRms / ref62Rms}", kotlin.math.abs((unaffected8kRms / ref62Rms) - 1.0) < 0.05)

        // Soft limiter: transparent below 0.88, smoothly bounded < 1.0 on huge peaks, NaN-safe
        assertEquals(0.5, com.deniscerri.ytdl.playback.audio.EqualizerDspChain.softLimit(0.5), 1e-9)
        val clamped = com.deniscerri.ytdl.playback.audio.EqualizerDspChain.softLimit(5.0)
        assertTrue("Expected soft-limited peak in (0.95, 1.0], got $clamped", clamped in 0.95..1.0)
        val chain = com.deniscerri.ytdl.playback.audio.EqualizerDspChain(48_000, 2)
        chain.updateParameters(flat.copy(balance = 1.0f))
        assertEquals(0.0, chain.processSample(0.5, 0), 1e-9)
        assertEquals(0.5, chain.processSample(0.5, 1), 1e-4)
        assertEquals(0.0, chain.processSample(Double.NaN, 1), 1e-9)

        // Serialization round-trip + custom presets + clamping
        val customPreset = com.deniscerri.ytdl.playback.audio.EqualizerPreset(
            id = "custom_iem",
            name = "IEM Warm",
            bandGainsDb = listOf(3f, 2f, 1f, 0f, -1f, 0f, 1f, 2f, 2.5f, 1.5f),
            preampDb = -1.5f,
            bassBoostDb = 2.0f,
            trebleBoostDb = 1.0f,
            isCustom = true,
        )
        val rich = com.deniscerri.ytdl.playback.audio.EqualizerState(
            enabled = true,
            presetId = customPreset.id,
            bandGainsDb = customPreset.bandGainsDb,
            preampDb = -1.5f,
            bassBoostDb = 2.0f,
            trebleBoostDb = 1.0f,
            balance = -0.25f,
            limiterEnabled = true,
            applyToVideo = false,
            customPresets = listOf(customPreset),
        )
        val roundTripped = com.deniscerri.ytdl.playback.audio.EqualizerState.fromJsonString(rich.toJsonString())
        assertEquals(rich, roundTripped)
        assertEquals("IEM Warm", roundTripped.summaryLabel())
    }

    @Test
    fun vaultSettings_videoEndBehaviorCountdownAndEqualizerRoundTrip() {
        val defaults = VaultSettings()
        assertEquals(VaultVideoEndBehavior.EXIT_TO_VAULT, defaults.videoEndBehavior)
        assertTrue(defaults.endCountdownEnabled)
        assertFalse(defaults.equalizerEnabled)

        val custom = defaults.copy(
            videoEndBehavior = VaultVideoEndBehavior.PLAY_NEXT_THEN_EXIT,
            endCountdownEnabled = false,
            equalizerEnabled = true,
            concurrentFragments = 6,
        )
        val parsed = VaultSettings.fromJsonString(custom.toJsonString())
        assertEquals(VaultVideoEndBehavior.PLAY_NEXT_THEN_EXIT, parsed.videoEndBehavior)
        assertFalse(parsed.endCountdownEnabled)
        assertTrue(parsed.equalizerEnabled)
        assertEquals(6, parsed.concurrentFragments)

        // Legacy JSON missing new fields falls back cleanly to defaults
        val legacy = VaultSettings.fromJsonString("""{"liveScrubPreview":true}""")
        assertEquals(VaultVideoEndBehavior.EXIT_TO_VAULT, legacy.videoEndBehavior)
        assertTrue(legacy.endCountdownEnabled)
        assertFalse(legacy.equalizerEnabled)
    }

    @Test
    fun sponsorBlock_highlightDefaultsToAutoFade10s() {
        assertEquals(
            com.deniscerri.ytdl.playback.chapters.SponsorBlockActionMode.AUTO_FADE_10S,
            com.deniscerri.ytdl.playback.chapters.SponsorBlockCategory.POI_HIGHLIGHT.defaultAction,
        )
        assertEquals(
            com.deniscerri.ytdl.playback.chapters.SponsorBlockActionMode.AUTO_FADE_10S,
            com.deniscerri.ytdl.playback.chapters.SponsorBlockActionMode.fromStored(
                "AUTO_FADE_10S",
                com.deniscerri.ytdl.playback.chapters.SponsorBlockActionMode.OFF,
            ),
        )
    }

    @Test
    fun vaultDownloadWorker_fragmentBudgetRespectsDeviceRamAndConcurrency() {
        // 1 fragment -> direct FFmpegFD (0 RAM budget)
        val single = com.deniscerri.ytdl.work.VaultDownloadWorker.computeVaultFragmentBudget(1, 1, 4.0)
        assertEquals(1, single.workers)
        assertEquals(0, single.maxRamBytes)

        // 4 GB phone (LG V30): max 4 workers, 20 MiB for 1 job, 8 MiB per job for 3 concurrent jobs
        val v30Single = com.deniscerri.ytdl.work.VaultDownloadWorker.computeVaultFragmentBudget(16, 1, 4.0)
        assertEquals(4, v30Single.workers)
        assertEquals(20 * 1024 * 1024, v30Single.maxRamBytes)

        val v30Multi = com.deniscerri.ytdl.work.VaultDownloadWorker.computeVaultFragmentBudget(16, 3, 4.0)
        assertEquals(4, v30Multi.workers)
        assertEquals(8 * 1024 * 1024, v30Multi.maxRamBytes)

        // 8 GB phone: max 6 workers, 32 MiB for 1 job
        val mid = com.deniscerri.ytdl.work.VaultDownloadWorker.computeVaultFragmentBudget(16, 1, 8.0)
        assertEquals(6, mid.workers)
        assertEquals(32 * 1024 * 1024, mid.maxRamBytes)

        // 12 GB phone: max 8 workers, 48 MiB for 1 job
        val high = com.deniscerri.ytdl.work.VaultDownloadWorker.computeVaultFragmentBudget(16, 1, 12.0)
        assertEquals(8, high.workers)
        assertEquals(48 * 1024 * 1024, high.maxRamBytes)
    }

    @Test
    fun equalizer_autoPreampSmoothCurveCrossfeedFftAndDeviceProfiles() {
        val boosted = com.deniscerri.ytdl.playback.audio.EqualizerState(
            enabled = true,
            bandGainsDb = listOf(0f, 6f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            preampDb = 2.0f,
            autoPreampEnabled = true,
            bassBoostDb = 2.0f,
        )
        // Auto-preamp overrides manual +2 dB with -(6.0 + 2.0*0.65) = -7.3 -> snapped to -7.5 dB
        assertEquals(-7.5f, boosted.effectivePreampDb(), 0.01f)
        assertEquals(2.0f, boosted.copy(autoPreampEnabled = false).effectivePreampDb(), 0.01f)

        // Smooth / linked curve dragging pulls ±1 (50%) and ±2 (18%) neighbors cleanly
        val smoothed = com.deniscerri.ytdl.playback.audio.EqualizerDefaults.applySmoothCurve(
            com.deniscerri.ytdl.playback.audio.EqualizerDefaults.FLAT_GAINS,
            bandIndex = 5,
            targetDb = 6.0f,
        )
        assertEquals(6.0f, smoothed[5], 0.01f)
        assertEquals(3.0f, smoothed[4], 0.01f)
        assertEquals(3.0f, smoothed[6], 0.01f)
        assertEquals(1.0f, smoothed[3], 0.01f)
        assertEquals(1.0f, smoothed[7], 0.01f)
        assertEquals(0.0f, smoothed[0], 0.01f)
        assertEquals(0.0f, smoothed[9], 0.01f)

        // Headphone crossfeed blends low-passed Left signal subtly into Right without clipping
        val cfChain = com.deniscerri.ytdl.playback.audio.EqualizerDspChain(48_000, 2)
        cfChain.updateParameters(com.deniscerri.ytdl.playback.audio.EqualizerState(enabled = true, crossfeedEnabled = true))
        var lastPair = 0.0 to 0.0
        for (i in 0 until 200) {
            lastPair = cfChain.processStereoFrame(0.6, 0.0)
        }
        assertTrue("Crossfeed left should stay dominant & finite: ${lastPair.first}", lastPair.first in 0.40..0.55)
        assertTrue("Crossfeed right should receive subtle cross-bleed: ${lastPair.second}", lastPair.second in 0.08..0.18)

        val dryChain = com.deniscerri.ytdl.playback.audio.EqualizerDspChain(48_000, 2)
        dryChain.updateParameters(com.deniscerri.ytdl.playback.audio.EqualizerState(enabled = true, crossfeedEnabled = false))
        val dryPair = dryChain.processStereoFrame(0.6, 0.0)
        assertEquals(0.0, dryPair.second, 1e-9)

        // Zero-permission 128-point Radix-2 FFT peaks at the injected 2 kHz tone
        val sr = 48_000
        val mono = FloatArray(com.deniscerri.ytdl.playback.audio.RealtimeSpectrumAnalyzer.FFT_SIZE) { n ->
            (0.6 * kotlin.math.sin(2.0 * kotlin.math.PI * 2000.0 * n / sr.toDouble())).toFloat()
        }
        val bars = com.deniscerri.ytdl.playback.audio.RealtimeSpectrumAnalyzer(sr, 1).computeFromMonoSamples(mono)
        assertEquals(com.deniscerri.ytdl.playback.audio.EqualizerDefaults.SPECTRUM_BAR_COUNT, bars.size)
        val midPeak = bars.slice(12..18).maxOrNull() ?: 0f
        val trebleEnd = bars.slice(21..23).maxOrNull() ?: 0f
        assertTrue("Expected strong 2 kHz peak ($midPeak) above treble floor ($trebleEnd)", midPeak > 0.55f && midPeak > trebleEnd + 0.25f)

        // Per-device route profiles round-trip cleanly
        val btProfile = com.deniscerri.ytdl.playback.audio.EqualizerDeviceProfile(
            enabled = true,
            presetId = "rock",
            bandGainsDb = listOf(4f, 3f, 1.5f, -1f, -1.5f, 0.5f, 2.5f, 3.5f, 4f, 4.5f),
            preampDb = -1.5f,
            autoPreampEnabled = true,
            crossfeedEnabled = true,
        )
        val stateWithDevices = com.deniscerri.ytdl.playback.audio.EqualizerState(
            enabled = true,
            perDeviceProfilesEnabled = true,
            smoothCurveEnabled = true,
            crossfeedEnabled = true,
            autoPreampEnabled = true,
            deviceProfiles = mapOf(com.deniscerri.ytdl.playback.audio.AudioOutputRoute.BLUETOOTH.id to btProfile),
        )
        val decoded = com.deniscerri.ytdl.playback.audio.EqualizerState.fromJsonString(stateWithDevices.toJsonString())
        assertEquals(stateWithDevices, decoded)
    }

    @Test
    fun vaultSettings_isolatedVaultEqualizerRoundTripLegacyMigrationAnd4KiBCap() {
        // Legacy vault JSON with only equalizerEnabled=true migrates cleanly
        val migrated = VaultSettings.fromJsonString("""{"equalizerEnabled":true}""")
        assertTrue(migrated.equalizerEnabled)
        assertTrue(migrated.vaultEqualizerState.enabled)

        // Custom Vault EQ state with > MAX_VAULT_EQ_PRESETS gets safely capped to fit inside 4096-byte cfg_*.bin
        val manyPresets = (1..18).map { i ->
            com.deniscerri.ytdl.playback.audio.EqualizerPreset(
                id = "vault_p_$i",
                name = "Vault Preset $i",
                bandGainsDb = listOf(1f, 2f, 0f, -1f, 0f, 1f, 2f, 1f, 0f, -1f),
                preampDb = -1f,
                isCustom = true,
            )
        }
        val vaultEq = com.deniscerri.ytdl.playback.audio.EqualizerState(
            enabled = true,
            presetId = "pop",
            bandGainsDb = listOf(-1f, 1.5f, 3f, 3.5f, 2f, 0f, -0.5f, 1f, 2.5f, 3f),
            autoPreampEnabled = true,
            smoothCurveEnabled = true,
            crossfeedEnabled = true,
            perDeviceProfilesEnabled = true, // must be stripped for Vault isolation
            deviceProfiles = mapOf("bluetooth" to com.deniscerri.ytdl.playback.audio.EqualizerDeviceProfile()),
            customPresets = manyPresets,
        )
        val settings = VaultSettings(
            equalizerEnabled = true,
            vaultEqualizerState = vaultEq,
        )
        val serialized = settings.toJsonString()
        assertTrue(
            "Serialized VaultSettings (${serialized.toByteArray(Charsets.UTF_8).size}B) must fit inside 4096B opaque slot",
            serialized.toByteArray(Charsets.UTF_8).size < com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto.TARGET_SETTINGS_BYTES - 128,
        )
        val restored = VaultSettings.fromJsonString(serialized)
        assertTrue(restored.equalizerEnabled)
        assertTrue(restored.vaultEqualizerState.enabled)
        assertEquals("pop", restored.vaultEqualizerState.presetId)
        assertTrue(restored.vaultEqualizerState.autoPreampEnabled)
        assertTrue(restored.vaultEqualizerState.smoothCurveEnabled)
        assertTrue(restored.vaultEqualizerState.crossfeedEnabled)
        assertFalse("Vault EQ must never persist public per-device route profiles", restored.vaultEqualizerState.perDeviceProfilesEnabled)
        assertTrue(restored.vaultEqualizerState.deviceProfiles.isEmpty())
        assertEquals(VaultSettings.MAX_VAULT_EQ_PRESETS, restored.vaultEqualizerState.customPresets.size)

        // RAM isolation check: updating Vault state never mutates public state, and clearVaultSessionState wipes it
        val publicBefore = com.deniscerri.ytdl.playback.audio.EqualizerStore.state.value
        com.deniscerri.ytdl.playback.audio.EqualizerStore.loadVaultState(restored.vaultEqualizerState)
        assertEquals("pop", com.deniscerri.ytdl.playback.audio.EqualizerStore.vaultState.value.presetId)
        assertEquals(publicBefore, com.deniscerri.ytdl.playback.audio.EqualizerStore.state.value)
        com.deniscerri.ytdl.playback.audio.EqualizerStore.clearVaultSessionState()
        assertFalse(com.deniscerri.ytdl.playback.audio.EqualizerStore.vaultState.value.enabled)
        assertEquals(
            com.deniscerri.ytdl.playback.audio.EqualizerDefaults.PRESET_FLAT_ID,
            com.deniscerri.ytdl.playback.audio.EqualizerStore.vaultState.value.presetId,
        )
    }

    @Test
    fun videoPlayerUtil_adaptiveResizePortraitWidescreenSafeguard() {
        val fit = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
        val zoom = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        val fill = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL

        // Horizontal 16:9 and square 1:1 in portrait -> forced to FIT
        assertFalse(com.deniscerri.ytdl.util.VideoPlayerUtil.canUseZoomOrFillInOrientation(true, 1920, 1080))
        assertFalse(com.deniscerri.ytdl.util.VideoPlayerUtil.canUseZoomOrFillInOrientation(true, 1080, 1080))
        assertFalse(com.deniscerri.ytdl.util.VideoPlayerUtil.canUseZoomOrFillInOrientation(true, 0, 0))
        assertEquals(fit, com.deniscerri.ytdl.util.VideoPlayerUtil.resolveEffectiveResizeMode(zoom, true, 1920, 1080))
        assertEquals(fit, com.deniscerri.ytdl.util.VideoPlayerUtil.resolveEffectiveResizeMode(fill, true, 1920, 1080))

        // Vertical 9:16 video in portrait -> Zoom & Fill allowed
        assertTrue(com.deniscerri.ytdl.util.VideoPlayerUtil.canUseZoomOrFillInOrientation(true, 1080, 1920))
        assertEquals(zoom, com.deniscerri.ytdl.util.VideoPlayerUtil.resolveEffectiveResizeMode(zoom, true, 1080, 1920))
        assertEquals(fill, com.deniscerri.ytdl.util.VideoPlayerUtil.resolveEffectiveResizeMode(fill, true, 1080, 1920))

        // Landscape -> Zoom & Fill always allowed for every aspect ratio
        assertTrue(com.deniscerri.ytdl.util.VideoPlayerUtil.canUseZoomOrFillInOrientation(false, 1920, 1080))
        assertTrue(com.deniscerri.ytdl.util.VideoPlayerUtil.canUseZoomOrFillInOrientation(false, 1080, 1920))
        assertEquals(zoom, com.deniscerri.ytdl.util.VideoPlayerUtil.resolveEffectiveResizeMode(zoom, false, 1920, 1080))
        assertEquals(fill, com.deniscerri.ytdl.util.VideoPlayerUtil.resolveEffectiveResizeMode(fill, false, 1920, 1080))
    }

    @Test
    fun equalizerStore_audioVideoVaultScopesAreIndependentWhilePublicPresetsShare() {
        val store = com.deniscerri.ytdl.playback.audio.EqualizerStore
        val audioScope = com.deniscerri.ytdl.playback.audio.EqualizerScope.AUDIO
        val videoScope = com.deniscerri.ytdl.playback.audio.EqualizerScope.VIDEO
        store.resetPublicStatesForTest()
        store.clearVaultSessionState()

        try {
            // Turning on Audio EQ + selecting Pop leaves Video EQ OFF and Flat
            store.selectPreset("pop", audioScope)
            assertTrue(store.state.value.enabled)
            assertEquals("pop", store.state.value.presetId)
            assertFalse("Video EQ must stay Off until explicitly enabled", store.videoState.value.enabled)
            assertEquals(com.deniscerri.ytdl.playback.audio.EqualizerDefaults.PRESET_FLAT_ID, store.videoState.value.presetId)

            // Tuning Video EQ independently (Rock) never overwrites Audio EQ (Pop)
            store.selectPreset("rock", videoScope)
            assertTrue(store.videoState.value.enabled)
            assertEquals("rock", store.videoState.value.presetId)
            assertEquals("pop", store.state.value.presetId)

            // Saving a custom preset in Audio makes it available in Video too, NEVER in Private Vault!
            store.setBandGain(0, 6.0f, audioScope)
            store.saveCustomPreset("Night IEM", audioScope)
            assertTrue(store.state.value.customPresets.any { it.name == "Night IEM" })
            assertTrue("Saved Audio custom preset should appear in Video preset list", store.videoState.value.customPresets.any { it.name == "Night IEM" })
            assertTrue("Private Vault must NEVER receive public custom presets", store.vaultState.value.customPresets.isEmpty())
            assertEquals("rock", store.videoState.value.presetId)

            // 512-point FFT analyzer distinguishes low-bass 120 Hz from high treble cleanly
            assertEquals(512, com.deniscerri.ytdl.playback.audio.RealtimeSpectrumAnalyzer.FFT_SIZE)
            val sr = 48_000
            val bassMono = FloatArray(com.deniscerri.ytdl.playback.audio.RealtimeSpectrumAnalyzer.FFT_SIZE) { n ->
                (0.7 * kotlin.math.sin(2.0 * kotlin.math.PI * 180.0 * n / sr.toDouble())).toFloat()
            }
            val bars = com.deniscerri.ytdl.playback.audio.RealtimeSpectrumAnalyzer(sr, 1).computeFromMonoSamples(bassMono)
            val bassPeak = bars.slice(0..7).maxOrNull() ?: 0f
            val trebleFloor = bars.slice(18..23).maxOrNull() ?: 0f
            assertTrue("512-pt FFT should peak strongly on 180 Hz bass ($bassPeak vs treble $trebleFloor)", bassPeak > 0.55f && bassPeak > trebleFloor + 0.30f)
        } finally {
            store.resetPublicStatesForTest()
            store.clearVaultSessionState()
        }
    }

    @Test
    fun vaultDownloadWorker_hlsFmp4UsesDelayMoovAndSkipsExtXMapInRawPipe() {
        val script = com.deniscerri.ytdl.work.VaultDownloadWorker.VAULT_PIPE
        // Both concurrent HLS pipeline and FFmpegFD fallback MUST pass +delay_moov so esds
        // AudioSpecificConfig is written after packet #1 (after aac_adtstoasc runs).
        val delayMoovMatches = Regex("""\+empty_moov\+delay_moov\+frag_keyframe\+default_base_moof""")
            .findAll(script)
            .count()
        assertEquals("Expected +delay_moov on both concurrent HLS and FFmpegFD fMP4 paths", 2, delayMoovMatches)
        assertFalse(
            "Must not emit +empty_moov+frag_keyframe without +delay_moov",
            script.contains("+empty_moov+frag_keyframe"),
        )
        // Raw pipe:<fd> HLS prefetcher must reject #EXT-X-MAP (fMP4 .m4s segments) and fall back to FFmpegFD
        val extMapBlock = script.substringAfter("if ln.startswith('#EXT-X-MAP:'):").substringBefore("if ln.startswith('#EXT-X-KEY:'):")
        assertTrue(
            "#EXT-X-MAP playlists must immediately return None to fall back cleanly to FFmpegFD",
            extMapBlock.contains("return None"),
        )
    }

    @Test
    fun vaultVideoRepairer_buildsRamOnlyPipeCommandsAndDetectsMissingAacConfig() {
        val repairer = com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer
        val losslessMp4 = repairer.buildFfmpegRepairCommand(
            ffmpegExe = "/bin/ffmpeg",
            mode = com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.RemuxMode.LOSSLESS_MP4,
            threads = 2,
        )
        assertTrue(losslessMp4.contains("pipe:0"))
        assertTrue(losslessMp4.contains("pipe:1"))
        assertTrue(losslessMp4.contains("+empty_moov+delay_moov+frag_keyframe+default_base_moof"))
        assertTrue(losslessMp4.contains("copy"))
        assertTrue(losslessMp4.contains("1024"))

        val rebuildAac = repairer.buildFfmpegRepairCommand(
            ffmpegExe = "/bin/ffmpeg",
            mode = com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.RemuxMode.REBUILD_AAC_MP4,
            threads = 2,
        )
        assertTrue(rebuildAac.contains("-c:v"))
        assertTrue(rebuildAac.contains("-c:a"))
        assertTrue(rebuildAac.contains("aac"))
        assertTrue(rebuildAac.contains("192k"))
        assertTrue(rebuildAac.contains("+empty_moov+delay_moov+frag_keyframe+default_base_moof"))

        val mkv = repairer.buildFfmpegRepairCommand(
            ffmpegExe = "/bin/ffmpeg",
            mode = com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.RemuxMode.LOSSLESS_MATROSKA,
            threads = 2,
        )
        assertTrue(mkv.contains("matroska"))
        assertTrue(mkv.contains("pipe:0"))
        assertTrue(mkv.contains("pipe:1"))
        assertTrue(mkv.contains("0:V:0"))
        assertTrue(mkv.contains("-sn"))
        assertTrue(mkv.contains("-dn"))

        // Broken 1-byte CodecPrivate / esds (`length=1; index=1`) must jump directly to AAC header rebuild
        val brokenCodecPrivateProbe = com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.ContainerProbe(
            sniffed = true,
            parseError = "length=1; index=1",
        )
        val brokenModes = repairer.selectCandidateModes(brokenCodecPrivateProbe)
        assertEquals(
            com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.RemuxMode.REBUILD_AAC_MP4,
            brokenModes.first(),
        )
        assertTrue(brokenModes.contains(com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.RemuxMode.REBUILD_AAC_MATROSKA))

        val brokenAacProbe = com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.ContainerProbe(
            sniffed = true,
            hasVideo = true,
            videoMime = androidx.media3.common.MimeTypes.VIDEO_H264,
            videoSamplesRead = 2,
            audioMime = androidx.media3.common.MimeTypes.AUDIO_AAC,
            audioHasInitData = false,
            audioSamplesRead = 2,
        )
        assertTrue("Missing AAC AudioSpecificConfig must trigger rebuild", brokenAacProbe.needsAacConfigRebuild)
        assertFalse("Broken AAC header must not pass MP4 verification", brokenAacProbe.isPlayableMp4Candidate)

        val fixedAacProbe = brokenAacProbe.copy(audioHasInitData = true)
        assertFalse(fixedAacProbe.needsAacConfigRebuild)
        assertTrue(fixedAacProbe.isPlayableMp4Candidate)
    }

    @Test
    fun videoPlayerUtil_sanitizesPathsUrisAndFormatsPlaybackRootCause() {
        val raw = "Invalid NAL length in /storage/emulated/0/Download/secret_clip.mp4 (vault://12345678-1234-1234-1234-123456789abc) https://private.example/token=abc"
        val sanitized = com.deniscerri.ytdl.util.VideoPlayerUtil.sanitizeTechnicalErrorText(raw)!!
        assertTrue(sanitized.contains("Invalid NAL length"))
        assertFalse("Must never leak storage file path", sanitized.contains("secret_clip"))
        assertFalse("Must never leak vault UUID", sanitized.contains("12345678-1234"))
        assertFalse("Must never leak URL or token", sanitized.contains("token=abc"))

        val rootCause = java.io.IOException("Offset to end of mdat was negative")
        val formatted = com.deniscerri.ytdl.util.VideoPlayerUtil.formatPlaybackErrorMessage(
            message = "Source error",
            errorCodeName = "ERROR_CODE_PARSING_CONTAINER_MALFORMED",
            cause = rootCause,
        )
        assertTrue("Formatted error should preserve root cause detail: $formatted", formatted.contains("Offset to end of mdat was negative"))
    }

    private fun <T : Throwable> assertThrows(expectedClass: Class<T>, block: () -> Unit) {
        try {
            block()
            fail("Expected ${expectedClass.simpleName} to be thrown")
        } catch (t: Throwable) {
            if (!expectedClass.isInstance(t)) {
                throw AssertionError(
                    "Expected ${expectedClass.simpleName} but got ${t::class.java.name}: ${t.message}",
                    t
                )
            }
        }
    }
}
