package com.deniscerri.ytdl.playback.seekbar

import com.deniscerri.ytdl.playback.audio.EqualizerPreset
import com.deniscerri.ytdl.playback.audio.EqualizerState
import com.deniscerri.ytdl.vault.VaultSettings
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeekbarStyleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun allTrackStylesAndPlayheadShapesRoundTrip() {
        assertEquals(10, SeekbarTrackStyle.entries.size)
        assertEquals(7, SeekbarPlayheadShape.entries.size)

        for (track in SeekbarTrackStyle.entries) {
            assertEquals(track, SeekbarTrackStyle.fromId(track.id))
            assertEquals(track, SeekbarTrackStyle.fromId(track.name))
        }
        assertEquals(
            SeekbarTrackStyle.COMET_TRAIL,
            SeekbarTrackStyle.fromId("unknown_style", SeekbarTrackStyle.COMET_TRAIL),
        )
        assertEquals(
            SeekbarTrackStyle.SLEEK_CAPSULE,
            SeekbarTrackStyle.fromId(null, SeekbarTrackStyle.SLEEK_CAPSULE),
        )

        for (head in SeekbarPlayheadShape.entries) {
            assertEquals(head, SeekbarPlayheadShape.fromId(head.id))
            assertEquals(head, SeekbarPlayheadShape.fromId(head.name))
        }
        assertEquals(
            SeekbarPlayheadShape.M3E_MORPH,
            SeekbarPlayheadShape.fromId("unknown_shape", SeekbarPlayheadShape.M3E_MORPH),
        )
        assertEquals(
            SeekbarPlayheadShape.PILL,
            SeekbarPlayheadShape.fromId("", SeekbarPlayheadShape.PILL),
        )
    }

    @Test
    fun configJsonRoundTripAndSummary() {
        val cfg = SeekbarStyleConfig(
            trackStyle = SeekbarTrackStyle.TWIN_RIBBON,
            playheadShape = SeekbarPlayheadShape.M3E_MORPH,
            colorMode = SeekbarColorMode.CUSTOM,
            customColorArgb = 0xFF34D399.toInt(),
        )
        val json = cfg.toJsonObject()
        val parsed = SeekbarStyleConfig.fromJsonObject(json, SeekbarStyleConfig.DEFAULT_AUDIO)
        assertEquals(cfg, parsed)
        assertEquals("Twin Ribbon · M3E Morph", cfg.summaryLabel())
        assertEquals(SeekbarColorMode.CUSTOM, parsed.colorMode)
        assertEquals(0xFF34D399.toInt(), parsed.customColorArgb)
    }

    @Test
    fun vaultSettingsSeekbarStyleRoundTripsInsideFixed4KiBSecretSlot() {
        val customPresets = List(VaultSettings.MAX_VAULT_EQ_PRESETS) { idx ->
            EqualizerPreset(
                id = "vault_preset_$idx",
                name = "Private Profile $idx",
                bandGainsDb = listOf(1f, 2f, 0f, -1f, 0.5f, 1.5f, 2f, -0.5f, 1f, 3f),
                isCustom = true,
            )
        }
        val expectedStyle = SeekbarStyleConfig(
            trackStyle = SeekbarTrackStyle.HEARTBEAT_PULSE,
            playheadShape = SeekbarPlayheadShape.M3E_MORPH,
            colorMode = SeekbarColorMode.AUTO_THUMBNAIL,
            customColorArgb = 0xFFF472B6.toInt(),
        )
        val settings = VaultSettings(
            equalizerEnabled = true,
            vaultEqualizerState = EqualizerState(
                enabled = true,
                applyToVideo = true,
                customPresets = customPresets,
            ),
            seekbarStyle = expectedStyle,
        )

        val rawJson = settings.toJsonString()
        val reparsed = VaultSettings.fromJsonString(rawJson)
        assertEquals(expectedStyle, reparsed.seekbarStyle)

        // Verify worst-case payload (max 12 EQ presets + seekbar style) fits inside fixed 4096-byte cfg_0.bin slot!
        val dek = VaultCryptoPrimitives.randomBytes(32)
        val slotFile = java.io.File(tempFolder.root, "cfg_0.bin")
        try {
            VaultSidecarCrypto.writeEncryptedFile(
                targetFile = slotFile,
                rootKey = dek,
                itemId = "settings_slot_0",
                purpose = VaultSidecarCrypto.PURPOSE_SETTINGS,
                plaintext = rawJson.toByteArray(Charsets.UTF_8),
            )
            assertEquals(VaultSidecarCrypto.TARGET_SETTINGS_BYTES.toLong(), slotFile.length())
            val decrypted = VaultSidecarCrypto.readEncryptedFile(
                sourceFile = slotFile,
                rootKey = dek,
                itemId = "settings_slot_0",
                purpose = VaultSidecarCrypto.PURPOSE_SETTINGS,
            )
            assertTrue(decrypted.isNotEmpty())
            val decoded = VaultSettings.fromJsonString(String(decrypted, Charsets.UTF_8))
            assertEquals(expectedStyle, decoded.seekbarStyle)
            assertEquals(VaultSettings.MAX_VAULT_EQ_PRESETS, decoded.vaultEqualizerState.customPresets.size)
        } finally {
            dek.fill(0)
        }
    }

    @Test
    fun vaultStyleStoreClearResetsToDefaultWithoutTouchingPublicDefaults() {
        val custom = SeekbarStyleConfig(
            trackStyle = SeekbarTrackStyle.COMET_TRAIL,
            playheadShape = SeekbarPlayheadShape.CLOVER,
        )
        SeekbarStyleStore.loadVaultStyle(custom)
        assertEquals(custom, SeekbarStyleStore.vaultStyle.value)

        SeekbarStyleStore.clearVaultStyle()
        assertEquals(SeekbarStyleConfig.DEFAULT_VAULT, SeekbarStyleStore.vaultStyle.value)
    }
}
