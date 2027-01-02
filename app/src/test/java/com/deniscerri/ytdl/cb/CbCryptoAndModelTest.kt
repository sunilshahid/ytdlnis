package com.deniscerri.ytdl.cb

import com.deniscerri.ytdl.util.CrashListener
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.charset.StandardCharsets

class CbCryptoAndModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun deriveLinkedBdk_separatesPrimaryDecoyAndRawVaultDek() {
        val vaultDek = VaultCryptoPrimitives.randomBytes(32)
        val primaryBdk = CbCryptoEngine.deriveLinkedBdk(vaultDek, isDecoy = false)
        val primaryBdkAgain = CbCryptoEngine.deriveLinkedBdk(vaultDek, isDecoy = false)
        val decoyBdk = CbCryptoEngine.deriveLinkedBdk(vaultDek, isDecoy = true)

        assertEquals(32, primaryBdk.size)
        assertArrayEquals(primaryBdk, primaryBdkAgain)
        assertFalse(primaryBdk.contentEquals(vaultDek))
        assertFalse(decoyBdk.contentEquals(vaultDek))
        assertFalse(primaryBdk.contentEquals(decoyBdk))
    }

    @Test
    fun standaloneEnvelope_unlockBackoffAndRecoveryPreserveBdk() {
        val phraseWords = CbCryptoEngine.generateRecoveryPhraseWords()
        assertEquals(12, phraseWords.size)
        val phrase = phraseWords.joinToString(" ")

        val created = CbCryptoEngine.createStandaloneEnvelope(
            passwordChars = "CorrectHorse!99".toCharArray(),
            recoveryPhraseChars = phrase.toCharArray(),
            preferArgon2 = false,
            pbkdf2FallbackIterations = 1_000,
        )
        val originalBdk = created.bdk.copyOf()

        // 1. Successful unlock
        val ok = CbCryptoEngine.unlockStandalone(
            envelope = created.envelope,
            passwordChars = "CorrectHorse!99".toCharArray(),
            nowMs = 10_000L,
            nowElapsedMs = 5_000L,
            bootCount = 1,
        )
        assertTrue(ok is CbCryptoEngine.StandaloneUnlockOutcome.Success)
        assertArrayEquals(originalBdk, (ok as CbCryptoEngine.StandaloneUnlockOutcome.Success).bdk)

        // 2. Three wrong passwords trigger 5s exponential backoff lockout
        var env = created.envelope
        for (i in 1..3) {
            val fail = CbCryptoEngine.unlockStandalone(
                envelope = env,
                passwordChars = "WrongPass!$i".toCharArray(),
                nowMs = 20_000L,
                nowElapsedMs = 10_000L,
                bootCount = 1,
            )
            assertTrue(fail is CbCryptoEngine.StandaloneUnlockOutcome.WrongPassword)
            env = (fail as CbCryptoEngine.StandaloneUnlockOutcome.WrongPassword).updatedEnvelope
            if (i < 3) assertEquals(0L, fail.backoffMs) else assertEquals(5_000L, fail.backoffMs)
        }

        // 3. Monotonic lockout blocks even if wall clock jumps forward trying to bypass cooldown
        val lockedForward = CbCryptoEngine.unlockStandalone(
            envelope = env,
            passwordChars = "CorrectHorse!99".toCharArray(),
            nowMs = 999_999L,
            nowElapsedMs = 12_000L,
            bootCount = 1,
        )
        assertTrue(lockedForward is CbCryptoEngine.StandaloneUnlockOutcome.LockedOut)
        assertEquals(3_000L, (lockedForward as CbCryptoEngine.StandaloneUnlockOutcome.LockedOut).remainingMs)

        // Rolling wall clock backward also stays locked (enforces maxOf(wallRem, monoRem))
        val lockedBackward = CbCryptoEngine.unlockStandalone(
            envelope = env,
            passwordChars = "CorrectHorse!99".toCharArray(),
            nowMs = 1_000L,
            nowElapsedMs = 12_000L,
            bootCount = 1,
        )
        assertTrue(lockedBackward is CbCryptoEngine.StandaloneUnlockOutcome.LockedOut)
        assertEquals(24_000L, (lockedBackward as CbCryptoEngine.StandaloneUnlockOutcome.LockedOut).remainingMs)

        // 4. Recovery after lockout preserves the exact same BDK under new password
        val recovered = CbCryptoEngine.recoverStandalone(
            envelope = env,
            recoveryPhraseChars = "  ${phrase.uppercase()}  ".toCharArray(),
            newPasswordChars = "BrandNewPass!42".toCharArray(),
            nowMs = 30_000L,
            nowElapsedMs = 20_000L,
            bootCount = 1,
        )
        assertTrue(recovered is CbCryptoEngine.StandaloneRecoveryOutcome.Success)
        val recSuccess = recovered as CbCryptoEngine.StandaloneRecoveryOutcome.Success
        assertArrayEquals(originalBdk, recSuccess.bdk)

        // Old password no longer works; new password unlocks same BDK
        val oldFail = CbCryptoEngine.unlockStandalone(recSuccess.updatedEnvelope, "CorrectHorse!99".toCharArray())
        assertTrue(oldFail is CbCryptoEngine.StandaloneUnlockOutcome.WrongPassword)
        val newOk = CbCryptoEngine.unlockStandalone(recSuccess.updatedEnvelope, "BrandNewPass!42".toCharArray())
        assertTrue(newOk is CbCryptoEngine.StandaloneUnlockOutcome.Success)
        assertArrayEquals(originalBdk, (newOk as CbCryptoEngine.StandaloneUnlockOutcome.Success).bdk)
    }

    @Test
    fun encryptedBlob_rejectsTamperWrongKeyAndCrossSlotAad() {
        val bdkA = VaultCryptoPrimitives.randomBytes(32)
        val bdkB = VaultCryptoPrimitives.randomBytes(32)
        val plain = """{"searchEngine":"DUCKDUCKGO"}""".toByteArray(StandardCharsets.UTF_8)

        val blob = CbCryptoEngine.encryptBlob(bdkA, CbProfileSlot.PRIMARY.aadLabel, plain)
        assertArrayEquals(plain, CbCryptoEngine.decryptBlob(bdkA, CbProfileSlot.PRIMARY.aadLabel, blob))

        // Cross-slot AAD fails
        var crossSlotFailed = false
        try {
            CbCryptoEngine.decryptBlob(bdkA, CbProfileSlot.DECOY.aadLabel, blob)
        } catch (_: Exception) {
            crossSlotFailed = true
        }
        assertTrue(crossSlotFailed)

        // Wrong key fails
        var wrongKeyFailed = false
        try {
            CbCryptoEngine.decryptBlob(bdkB, CbProfileSlot.PRIMARY.aadLabel, blob)
        } catch (_: Exception) {
            wrongKeyFailed = true
        }
        assertTrue(wrongKeyFailed)

        // Bit flip tamper fails
        val tampered = blob.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0x01).toByte()
        var tamperFailed = false
        try {
            CbCryptoEngine.decryptBlob(bdkA, CbProfileSlot.PRIMARY.aadLabel, tampered)
        } catch (_: Exception) {
            tamperFailed = true
        }
        assertTrue(tamperFailed)
    }

    @Test
    fun domainMatcher_handlesSubdomainsAndRejectsSuffixSpoofing() {
        val allowed = setOf("Example.com", ".proton.me")
        assertTrue(CbDomainMatcher.isFireproof("example.com", allowed))
        assertTrue(CbDomainMatcher.isFireproof("www.example.com", allowed))
        assertTrue(CbDomainMatcher.isFireproof(".sub.example.com", allowed))
        assertTrue(CbDomainMatcher.isFireproof("https://mail.proton.me/u/0/inbox", allowed))

        // Suffix spoofing MUST be rejected
        assertFalse(CbDomainMatcher.isFireproof("notexample.com", allowed))
        assertFalse(CbDomainMatcher.isFireproof("evil-proton.me", allowed))
        assertFalse(CbDomainMatcher.isFireproof("", allowed))
    }

    @Test
    fun fireBurn_preservesOnlyFireproofCookiesAndHonorsBookmarkPolicy() {
        val state = CbPersistedState(
            cookies = listOf(
                CbCookieEntry(name = "sid", value = "1", domain = ".trusted.org"),
                CbCookieEntry(name = "track", value = "2", domain = ".eviltrusted.org"),
                CbCookieEntry(name = "part", value = "3", domain = "cdn.other.net", partitionTopLevelSite = "https://app.trusted.org"),
                CbCookieEntry(name = "leak", value = "4", domain = "trusted.org", partitionTopLevelSite = "https://tracker.net"),
            ),
            bookmarks = listOf(
                CbBookmarkEntry(id = "1", title = "Trusted", url = "https://trusted.org/home"),
                CbBookmarkEntry(id = "2", title = "News", url = "https://news.site/article"),
            ),
            fireproofDomains = setOf("trusted.org"),
            tabs = listOf(
                CbTabSnapshot(id = "t1", url = "https://trusted.org/page", title = "T", isActive = true),
                CbTabSnapshot(id = "t2", url = "https://news.site/x", title = "N", isActive = false),
            ),
        )

        val burnedKeepBm = CbCryptoEngine.burnNonFireproofState(state, keepBookmarksOnFire = true)
        assertTrue(burnedKeepBm.tabs.isEmpty())
        assertEquals(listOf("sid", "part"), burnedKeepBm.cookies.map { it.name })
        assertEquals(2, burnedKeepBm.bookmarks.size)

        val burnedDropNonFireproofBm = CbCryptoEngine.burnNonFireproofState(state, keepBookmarksOnFire = false)
        assertTrue(burnedDropNonFireproofBm.tabs.isEmpty())
        assertEquals(listOf("sid", "part"), burnedDropNonFireproofBm.cookies.map { it.name })
        assertEquals(listOf("1"), burnedDropNonFireproofBm.bookmarks.map { it.id })
    }

    @Test
    fun searchResolver_blocksDangerousSchemesAndHandlesDomainsAndQueries() {
        val ddg = CbSearchEngine.DUCKDUCKGO
        assertEquals("https://example.com/watch?v=1", CbSearchEngine.resolveNavigationInput("example.com/watch?v=1", ddg))
        assertEquals("http://localhost:8080/test", CbSearchEngine.resolveNavigationInput("localhost:8080/test", ddg))
        assertTrue(CbSearchEngine.resolveNavigationInput("privacy browsers", ddg).startsWith("https://duckduckgo.com/?q="))

        // Dangerous schemes are never navigated directly — treated as harmless search text
        for (scheme in listOf("javascript:alert(1)", "file:///etc/passwd", "data:text/html,hi", "chrome://settings")) {
            val resolved = CbSearchEngine.resolveNavigationInput(scheme, ddg)
            assertTrue("Expected search URL for $scheme, got $resolved", resolved.startsWith("https://duckduckgo.com/?q="))
            assertNotEquals(scheme, resolved)
        }
    }

    @Test
    fun storageParsers_survivePartialLegacyJsonWithoutNullDefaults() {
        val partialMeta = CbStorage.parsePublicMeta(JsonParser.parseString("""{"initialized":true}""").asJsonObject)
        assertTrue(partialMeta.initialized)
        assertEquals(CbAuthMode.LINKED_TO_VAULT, partialMeta.authMode)
        assertEquals(CbDockPosition.BOTTOM, partialMeta.dockPosition)

        val partialSettings = CbStorage.parseEncryptedSettings(JsonParser.parseString("""{"searchEngine":"BRAVE"}""").asJsonObject)
        assertEquals(CbSearchEngine.BRAVE, partialSettings.searchEngine)
        assertFalse(partialSettings.liveSearchSuggestions)
        assertEquals(CbTabViewStyle.PRIVACY_CARDS, partialSettings.tabViewStyle)
        assertTrue(partialSettings.screenshotProtectionEnabled)
        assertFalse(partialSettings.dontFetchData)
        assertTrue(partialSettings.safeBrowsingEnabled)

        val explicitFlags = CbStorage.parseEncryptedSettings(
            JsonParser.parseString(
                """{"screenshotProtectionEnabled":false,"dontFetchData":true,"safeBrowsingEnabled":false,"allowOutsideAppCookies":true}"""
            ).asJsonObject
        )
        assertFalse(explicitFlags.screenshotProtectionEnabled)
        assertTrue(explicitFlags.dontFetchData)
        assertFalse(explicitFlags.safeBrowsingEnabled)
        assertEquals(CbDownloadEngine.YT_DLP, partialSettings.downloadEngine)
        assertEquals(8, partialSettings.vortexConnections)
        assertTrue(partialSettings.vortexDeepSniffing)

        val vortexSettings = CbStorage.parseEncryptedSettings(
            JsonParser.parseString(
                """{"downloadEngine":"VORTEX_IDM","vortexConnections":16,"vortexDeepSniffing":false}"""
            ).asJsonObject
        )
        assertEquals(CbDownloadEngine.VORTEX_IDM, vortexSettings.downloadEngine)
        assertEquals(16, vortexSettings.vortexConnections)
        assertFalse(vortexSettings.vortexDeepSniffing)

        // Encrypted round-trip preserves Vortex engine settings cleanly
        val bdk = VaultCryptoPrimitives.randomBytes(32)
        val dir = tempFolder.newFolder("cb_vortex_settings")
        CbStorage.saveEncryptedSettingsInDir(dir, bdk, CbProfileSlot.PRIMARY, vortexSettings)
        val loaded = CbStorage.loadEncryptedSettingsInDir(dir, bdk, CbProfileSlot.PRIMARY)
        assertEquals(CbDownloadEngine.VORTEX_IDM, loaded.downloadEngine)
        assertEquals(16, loaded.vortexConnections)
        assertFalse(loaded.vortexDeepSniffing)

        // Default auto-lock is Immediate (0s); legacy v1 default (60s) migrates to 0s, while v2 explicit timeout is preserved
        assertEquals(0, CbEncryptedSettings().autoLockSeconds)
        val migratedLegacy = CbStorage.parseEncryptedSettings(
            JsonParser.parseString("""{"schemaVersion":1,"autoLockSeconds":60}""").asJsonObject
        )
        assertEquals(0, migratedLegacy.autoLockSeconds)
        assertEquals(CbEncryptedSettings.CURRENT_SCHEMA_VERSION, migratedLegacy.schemaVersion)
        val explicitV2 = CbStorage.parseEncryptedSettings(
            JsonParser.parseString("""{"schemaVersion":2,"autoLockSeconds":300}""").asJsonObject
        )
        assertEquals(300, explicitV2.autoLockSeconds)
    }

    @Test
    fun urlNormalizer_sameLogicalDocumentPreservesSpaButResetsYoutubeVideoChanges() {
        assertTrue(
            CbUrlNormalizer.isSameLogicalDocument(
                "https://example.com/watch/123",
                "https://example.com/watch/123#t=42",
            )
        )
        assertTrue(
            CbUrlNormalizer.isSameLogicalDocument(
                "https://example.com/player?autoplay=0",
                "https://example.com/player?autoplay=1&muted=0",
            )
        )
        assertFalse(
            CbUrlNormalizer.isSameLogicalDocument(
                "https://example.com/video/1",
                "https://example.com/video/2",
            )
        )
        // YouTube SPA navigation between two video IDs MUST reset captured streams
        assertFalse(
            CbUrlNormalizer.isSameLogicalDocument(
                "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
                "https://m.youtube.com/watch?v=9bZkp7q19f0",
            )
        )
        assertTrue(
            CbUrlNormalizer.isSameLogicalDocument(
                "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
                "https://m.youtube.com/watch?v=dQw4w9WgXcQ&t=35s",
            )
        )
    }

    @Test
    fun crashListener_classifiesSensitiveProcessesAndCbVaultText() {
        // Entry-point process classification (HIGH-09)
        assertTrue(CrashListener.isSensitiveProcessName("com.deniscerri.ytdl.extended.debug:cb"))
        assertTrue(CrashListener.isSensitiveProcessName("com.deniscerri.ytdl:incognito_process"))
        assertTrue(CrashListener.isSensitiveProcessName("com.deniscerri.ytdl:tab0"))
        assertTrue(CrashListener.isSensitiveProcessName("com.deniscerri.ytdl:isolatedTab1"))
        assertTrue(CrashListener.isSensitiveProcessName("com.deniscerri.ytdl:gpu"))
        assertTrue(CrashListener.isSensitiveProcessName("com.deniscerri.ytdl:socket"))
        assertTrue(CrashListener.isSensitiveProcessName("com.deniscerri.ytdl:media"))
        assertFalse(CrashListener.isSensitiveProcessName("com.deniscerri.ytdl.extended.debug"))
        assertFalse(CrashListener.isSensitiveProcessName(""))
        assertFalse(CrashListener.isSensitiveProcessName(null))

        // Text / stacktrace classification covers Confidential Browser, Gecko, and Vault workers
        assertTrue(CrashListener.isVaultSensitiveText("at com.deniscerri.ytdl.cb.CbKeyBridgeService.onTransact"))
        assertTrue(CrashListener.isVaultSensitiveText("ConfidentialBrowserActivity crashed"))
        assertTrue(CrashListener.isVaultSensitiveText("org.mozilla.geckoview.GeckoRuntime"))
        assertTrue(CrashListener.isVaultSensitiveText("job cbmeta_1234 failed"))
        assertTrue(CrashListener.isVaultSensitiveText("VaultCooldownCheckpointWorker failed"))
        assertFalse(CrashListener.isVaultSensitiveText("at com.deniscerri.ytdl.MainActivity.onCreate"))
    }

    @Test
    fun urlNormalizer_canonicalizesYoutubeSingleVideoAndPreservesNonYoutubeAndPlaylists() {
        // Real failing mobile Radio/Mix URL reported by user
        val mobileRadioUrl =
            "https://m.youtube.com/watch?v=ElZfdU54Cp8&list=RDElZfdU54Cp8&start_radio=1&pp=ygUMYXBuYSBiYW5hIGxloAcB"
        assertEquals(
            "https://www.youtube.com/watch?v=ElZfdU54Cp8",
            CbUrlNormalizer.normalizeForExtraction(mobileRadioUrl),
        )

        // Short youtu.be URL with tracking params
        assertEquals(
            "https://www.youtube.com/watch?v=ElZfdU54Cp8",
            CbUrlNormalizer.normalizeForExtraction("https://youtu.be/ElZfdU54Cp8?si=abc123&list=RDElZfdU54Cp8"),
        )

        // Explicit YouTube playlist and Shorts URLs stay untouched
        val playlistUrl = "https://www.youtube.com/playlist?list=PL1234567890"
        assertEquals(playlistUrl, CbUrlNormalizer.normalizeForExtraction(playlistUrl))

        val shortsUrl = "https://m.youtube.com/shorts/ElZfdU54Cp8?feature=share"
        assertEquals(shortsUrl, CbUrlNormalizer.normalizeForExtraction(shortsUrl))

        // ALL non-YouTube URLs MUST remain 100% byte-for-byte untouched (preserving tokens/IDs)
        val nonYoutubeUrls = listOf(
            "https://vimeo.com/123456789?h=abcdef1234",
            "https://www.dailymotion.com/video/x8abcde?playlist=x6test",
            "https://cdn.example.net/stream/master.m3u8?token=xyz987&expires=1999999999&v=ElZfdU54Cp8",
            "https://example.org/watch?v=ElZfdU54Cp8&list=RD123&sig=keepme",
        )
        for (url in nonYoutubeUrls) {
            assertEquals(url, CbUrlNormalizer.normalizeForExtraction(url))
        }
    }

    @Test
    fun urlNormalizer_distinguishesSignedInYoutubeCookiesFromGuestCookies() {
        val guestOnly = """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	1893456000	VISITOR_INFO1_LIVE	abc123guest
            .youtube.com	TRUE	/	TRUE	1893456000	SOCS	CAESEwgDEgk0ODE3Nzk3MjQaAmVuIAEaBgiA_LyaBg
            .youtube.com	TRUE	/	FALSE	1893456000	YSC	session_guest
            .example.com	TRUE	/	TRUE	1893456000	SID	non_youtube_sid
            .youtube.com	TRUE	/	TRUE	1893456000	SID	deleted
        """.trimIndent()
        assertFalse(CbUrlNormalizer.hasSignedInYoutubeCookies(null))
        assertFalse(CbUrlNormalizer.hasSignedInYoutubeCookies(""))
        assertFalse(CbUrlNormalizer.hasSignedInYoutubeCookies(guestOnly))

        val signedInHttpOnly = """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	1893456000	VISITOR_INFO1_LIVE	abc123
            #HttpOnly_.youtube.com	TRUE	/	TRUE	1893456000	__Secure-3PSID	g.a000signedinTokenValue
        """.trimIndent()
        assertTrue(CbUrlNormalizer.hasSignedInYoutubeCookies(signedInHttpOnly))

        val signedInSapisid = ".youtube.com\tTRUE\t/\tTRUE\t1893456000\tSAPISID\treal_sapisid_value"
        assertTrue(CbUrlNormalizer.hasSignedInYoutubeCookies(signedInSapisid))
    }

    @Test
    fun cbSessionManager_staleSettingsAndStateWritesRejectedAcrossBurnAndSessionSwitch() {
        val dir = tempFolder.newFolder("cb_session_interleave")
        val bdk1 = VaultCryptoPrimitives.randomBytes(32)
        val bdk2 = VaultCryptoPrimitives.randomBytes(32)
        try {
            // 1. Unlock session 1 (PRIMARY, ENCRYPTED_SESSION)
            CbStorage.saveEncryptedSettingsInDir(
                dir,
                bdk1,
                CbProfileSlot.PRIMARY,
                CbEncryptedSettings(
                    searchEngine = CbSearchEngine.DUCKDUCKGO,
                    storageMode = CbStorageMode.ENCRYPTED_SESSION,
                ),
            )
            CbSessionManager.unlockWithBdkInDir(dir, bdk1.copyOf(), CbProfileSlot.PRIMARY, decoy = false)

            // Deterministic interleaving (ASTRA-1): delayed updateSettings from session 1 fires
            // AFTER session 1 locks and session 2 (DECOY) unlocks -> MUST NOT write disk or
            // overwrite session 2's in-memory settings!
            val committedStaleSettings = CbSessionManager.updateSettingsInDir(
                rootDir = dir,
                updated = CbEncryptedSettings(
                    searchEngine = CbSearchEngine.BRAVE,
                    storageMode = CbStorageMode.ENCRYPTED_SESSION,
                ),
                beforeDiskWriteForTest = {
                    CbSessionManager.lockAndZeroize()
                    CbSessionManager.unlockWithBdkInDir(dir, bdk2.copyOf(), CbProfileSlot.DECOY, decoy = true)
                },
            )
            assertFalse("Stale settings write from superseded session must be rejected", committedStaleSettings)
            assertEquals(CbProfileSlot.DECOY, CbSessionManager.profileSlot)
            assertEquals(CbSearchEngine.DUCKDUCKGO, CbSessionManager.settings.searchEngine)
            // Disk for PRIMARY must remain DUCKDUCKGO (not overwritten with BRAVE!)
            assertEquals(
                CbSearchEngine.DUCKDUCKGO,
                CbStorage.loadEncryptedSettingsInDir(dir, bdk1, CbProfileSlot.PRIMARY).searchEngine,
            )

            // 2. Deterministic interleaving (HIGH-12): delayed updateAndPersistState from session
            // fires AFTER Fire Burn -> MUST NOT resurrect burned cookies/tabs on disk!
            CbSessionManager.lockAndZeroize()
            CbSessionManager.unlockWithBdkInDir(dir, bdk1.copyOf(), CbProfileSlot.PRIMARY, decoy = false)
            val preBurnState = CbPersistedState(
                cookies = listOf(CbCookieEntry(name = "track", value = "secret", domain = ".evil.test")),
                tabs = listOf(CbTabSnapshot(id = "t1", url = "https://evil.test", title = "Evil", isActive = true)),
            )
            val committedAfterBurn = CbSessionManager.updateAndPersistStateInDir(
                rootDir = dir,
                updated = preBurnState,
                beforeDiskWriteForTest = {
                    CbSessionManager.burnSessionInDir(dir, shutdownGecko = false)
                },
            )
            assertFalse("Stale state checkpoint after Fire Burn must be rejected", committedAfterBurn)
            assertFalse(CbSessionManager.isUnlocked.value)
            val reloadedAfterBurn = CbStorage.loadPersistedStateInDir(dir, bdk1, CbProfileSlot.PRIMARY)
            assertTrue("Burned cookies must not be resurrected", reloadedAfterBurn.cookies.isEmpty())
            assertTrue("Burned tabs must not be resurrected", reloadedAfterBurn.tabs.isEmpty())

            // 3. Failed unlockWithBdk (wrong BDK -> AEADBadTagException) MUST still wipe caller's BDK bytes!
            val wrongBdk = VaultCryptoPrimitives.randomBytes(32)
            var failedAead = false
            try {
                CbSessionManager.unlockWithBdkInDir(dir, wrongBdk, CbProfileSlot.PRIMARY, decoy = false)
            } catch (_: java.security.GeneralSecurityException) {
                failedAead = true
            }
            assertTrue("Wrong BDK must throw AEAD failure", failedAead)
            assertTrue("Caller BDK buffer must be wiped in finally even on AEAD failure", wrongBdk.all { it == 0.toByte() })
        } finally {
            CbSessionManager.lockAndZeroize()
            bdk1.fill(0)
            bdk2.fill(0)
        }
    }

    @Test
    fun wave4_standaloneLockoutSurvivesRebootClockJump_corruptedMetaFailsClosed_andDomainMatcherHandlesUnescapedUrls() {
        // 1. HIGH-14: Standalone CB lockout survives reboot + forward wall-clock jump
        val phrase = CbCryptoEngine.generateRecoveryPhraseWords().joinToString(" ")
        val created = CbCryptoEngine.createStandaloneEnvelope(
            passwordChars = "StrongPass!77".toCharArray(),
            recoveryPhraseChars = phrase.toCharArray(),
            preferArgon2 = false,
            pbkdf2FallbackIterations = 1_000,
        )
        var env = created.envelope
        for (i in 1..3) {
            val fail = CbCryptoEngine.unlockStandalone(
                envelope = env,
                passwordChars = "Wrong!$i".toCharArray(),
                nowMs = 100_000L,
                nowElapsedMs = 50_000L,
                bootCount = 7,
            ) as CbCryptoEngine.StandaloneUnlockOutcome.WrongPassword
            env = fail.updatedEnvelope
        }
        assertEquals(100_000L, env.lockoutScheduledAtMs)
        assertEquals(105_000L, env.lockoutUntilMs)
        // Reboot to bootCount = 8 (elapsed=1_000ms) and jump wall clock +1 year forward -> MUST STILL BE LOCKED!
        val postRebootJump = CbCryptoEngine.unlockStandalone(
            envelope = env,
            passwordChars = "StrongPass!77".toCharArray(),
            nowMs = 100_000L + 31_536_000_000L,
            nowElapsedMs = 1_000L,
            bootCount = 8,
        )
        assertTrue("Reboot + wall-clock jump must NOT bypass Standalone CB cooldown", postRebootJump is CbCryptoEngine.StandaloneUnlockOutcome.LockedOut)
        assertEquals(4_000L, (postRebootJump as CbCryptoEngine.StandaloneUnlockOutcome.LockedOut).remainingMs)

        // 2. HIGH-14: Corrupted cb_meta.json classified as Corrupted (never Missing)
        val metaDir = tempFolder.newFolder("cb_meta_state")
        assertTrue(CbStorage.loadPublicMetaStateInDir(metaDir) is CbStorage.CbPublicMetaLoadState.Missing)
        java.io.File(metaDir, "cb_meta.json").writeText("{corrupted-json", StandardCharsets.UTF_8)
        assertTrue(CbStorage.loadPublicMetaStateInDir(metaDir) is CbStorage.CbPublicMetaLoadState.Corrupted)

        // 3. MED-11: CbDomainMatcher extracts host cleanly even on URLs with unescaped characters
        assertEquals(
            "video.example.org",
            CbDomainMatcher.normalizeDomain("https://video.example.org/watch?q=hello world&tag=[hd]#frag"),
        )
        assertTrue(
            CbDomainMatcher.isFireproof(
                "https://sub.trusted.org/path?query=a b|c",
                setOf("trusted.org"),
            )
        )
    }

    @Test
    fun ytdlpErrorClassifier_stripsAndroidLinkerWarningsAndDetectsBotCheckCookies() {
        val noisyBotError = """
            WARNING: linker: Warning: "/data/app/com.deniscerri.ytdl.extended.debug-j4gnkQmIQ_TXDTshhZTVjg==/lib/arm64/libc++_shared.so" has unsupported flags DT_FLAGS_1=0x81
            WARNING: [youtube] GO3s0Qz0KJE: nsig extraction failed
            ERROR: [youtube] GO3s0Qz0KJE: Sign in to confirm you’re not a bot. Use --cookies-from-browser or --cookies for the authentication.
        """.trimIndent()
        val classified = com.deniscerri.ytdl.util.YtDlpErrorClassifier.classify(noisyBotError)
        assertEquals(com.deniscerri.ytdl.util.YtDlpErrorCategory.BOT_CHECK_COOKIES, classified.category)
        assertTrue(classified.requiresCookies)
        assertEquals("Bot detection — cookies required", classified.headline)
        assertFalse("Clean line must strip Android linker warning", classified.cleanErrorLine.contains("libc++_shared.so"))
        assertTrue(classified.cleanErrorLine.contains("Sign in to confirm"))

        val ageError = com.deniscerri.ytdl.util.YtDlpErrorClassifier.classify(
            "ERROR: [youtube] abc: Sign in to confirm your age. This video may be inappropriate for some users."
        )
        assertEquals(com.deniscerri.ytdl.util.YtDlpErrorCategory.LOGIN_REQUIRED, ageError.category)
        assertTrue(ageError.requiresCookies)

        val igLoginError = com.deniscerri.ytdl.util.YtDlpErrorClassifier.classify(
            "ERROR: [Instagram] xyz: Requested content is not available, rate-limit reached or login required. Use --cookies-from-browser or --cookies for the authentication."
        )
        assertEquals(com.deniscerri.ytdl.util.YtDlpErrorCategory.LOGIN_REQUIRED, igLoginError.category)
        assertTrue(igLoginError.requiresCookies)

        val genericError = com.deniscerri.ytdl.util.YtDlpErrorClassifier.classify(
            "WARNING: linker: Warning: libc++_shared.so\nERROR: Unsupported URL: https://example.com"
        )
        assertEquals(com.deniscerri.ytdl.util.YtDlpErrorCategory.UNAVAILABLE, genericError.category)
        assertFalse(genericError.requiresCookies)
        assertEquals("Unsupported URL: https://example.com", genericError.cleanErrorLine)
    }

    @Test
    fun outsideCookieFilter_sendsCookiesStrictlyToIntendedWebsiteOnly() {
        val nowSec = 1_800_000_000L
        val futureSec = nowSec + 86_400L
        val pastSec = nowSec - 60L

        val mixedJar = """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	$futureSec	SID	yt_fresh_sid
            .youtube.com	TRUE	/	TRUE	$futureSec	SID	yt_stale_duplicate
            #HttpOnly_.youtube.com	TRUE	/	TRUE	$futureSec	__Secure-3PSID	yt_httponly_secret
            .youtube.com	TRUE	/	TRUE	$pastSec	OLD_SID	yt_expired
            .youtube.com	TRUE	/	TRUE	$futureSec	REMOVED	deleted
            .google.com	TRUE	/	TRUE	$futureSec	SAPISID	goog_sapisid
            .vimeo.com	TRUE	/	TRUE	$futureSec	vimeo_auth	vimeo_secret
            .instagram.com	TRUE	/	TRUE	$futureSec	sessionid	ig_secret
            .x.com	TRUE	/	TRUE	$futureSec	auth_token	x_secret
            .twitter.com	TRUE	/	TRUE	$futureSec	ct0	tw_csrf
            .evil-youtube.com	TRUE	/	TRUE	$futureSec	SID	evil_yt_cookie
            .youtube.com.attacker.com	TRUE	/	TRUE	$futureSec	SID	attacker_cookie
            .com	TRUE	/	TRUE	$futureSec	BAD	tld_poison
            .co.uk	TRUE	/	TRUE	$futureSec	BAD2	cctld_poison
            .github.io	TRUE	/	TRUE	$futureSec	BAD3	shared_host_poison
            a.github.io	FALSE	/	TRUE	$futureSec	SITE_A	secret_a
            b.github.io	FALSE	/	TRUE	$futureSec	SITE_B	secret_b
            admin.company.com	FALSE	/	TRUE	$futureSec	ADMIN_SESS	admin_only_secret
            video.company.com	FALSE	/	TRUE	$futureSec	VID_SESS	video_ok_secret
        """.trimIndent()

        // 1. YouTube receives ONLY YouTube/Google cookies (fresh deduped, HttpOnly kept, no expired/deleted, zero other sites)
        val forYoutube = CbOutsideCookieFilter.filterForUrl(mixedJar, "https://m.youtube.com/watch?v=ElZfdU54Cp8", nowSec)
        assertTrue(forYoutube.contains("yt_fresh_sid"))
        assertFalse("Duplicate older cookie must be deduplicated", forYoutube.contains("yt_stale_duplicate"))
        assertTrue("#HttpOnly_ prefix must be preserved", forYoutube.contains("#HttpOnly_.youtube.com") && forYoutube.contains("yt_httponly_secret"))
        assertTrue(forYoutube.contains("goog_sapisid"))
        assertFalse("Expired cookie must be dropped", forYoutube.contains("yt_expired"))
        assertFalse("Deleted cookie must be dropped", forYoutube.contains("REMOVED"))
        assertFalse("Vimeo cookies must NEVER go to YouTube", forYoutube.contains("vimeo_secret"))
        assertFalse("Instagram cookies must NEVER go to YouTube", forYoutube.contains("ig_secret"))
        assertFalse("X cookies must NEVER go to YouTube", forYoutube.contains("x_secret"))
        assertFalse("Spoofed evil-youtube cookies must NEVER match", forYoutube.contains("evil_yt_cookie"))
        assertFalse("Attacker subdomain cookies must NEVER match", forYoutube.contains("attacker_cookie"))
        assertFalse("TLD poison must NEVER match", forYoutube.contains("tld_poison"))

        // 2. Vimeo receives ONLY Vimeo cookies — ZERO YouTube or Google cookies!
        val forVimeo = CbOutsideCookieFilter.filterForUrl(mixedJar, "https://vimeo.com/123456", nowSec)
        assertTrue(forVimeo.contains("vimeo_secret"))
        assertFalse("YouTube cookies must NEVER go to Vimeo", forVimeo.contains("yt_fresh_sid"))
        assertFalse("YouTube HttpOnly cookies must NEVER go to Vimeo", forVimeo.contains("yt_httponly_secret"))
        assertFalse("Google cookies must NEVER go to Vimeo", forVimeo.contains("goog_sapisid"))
        assertFalse("Instagram cookies must NEVER go to Vimeo", forVimeo.contains("ig_secret"))
        assertFalse("TLD poison must NEVER go to Vimeo", forVimeo.contains("tld_poison"))

        // 3. Suffix-spoofed / lookalike sites NEVER receive YouTube or Google cookies
        val forEvilYt = CbOutsideCookieFilter.filterForUrl(mixedJar, "https://evil-youtube.com/watch?v=1", nowSec)
        assertTrue(forEvilYt.contains("evil_yt_cookie"))
        assertFalse(forEvilYt.contains("yt_fresh_sid"))
        assertFalse(forEvilYt.contains("goog_sapisid"))

        val forAttacker = CbOutsideCookieFilter.filterForUrl(mixedJar, "https://youtube.com.attacker.com/watch?v=1", nowSec)
        assertTrue(forAttacker.contains("attacker_cookie"))
        assertFalse(forAttacker.contains("yt_fresh_sid"))
        assertFalse(forAttacker.contains("goog_sapisid"))

        // 4. Directional check: Google.com NEVER receives YouTube cookies
        val forGoogle = CbOutsideCookieFilter.filterForUrl(mixedJar, "https://drive.google.com/file/d/1", nowSec)
        assertTrue(forGoogle.contains("goog_sapisid"))
        assertFalse("YouTube cookies must NOT be sent to google.com", forGoogle.contains("yt_fresh_sid"))

        // 5. X/Twitter alias shares only x.com & twitter.com — zero YouTube/Vimeo/Instagram
        val forX = CbOutsideCookieFilter.filterForUrl(mixedJar, "https://x.com/user/status/999", nowSec)
        assertTrue(forX.contains("x_secret"))
        assertTrue(forX.contains("tw_csrf"))
        assertFalse(forX.contains("yt_fresh_sid"))
        assertFalse(forX.contains("vimeo_secret"))

        // 6. Shared hosting & multi-label public suffix isolation (b.github.io != a.github.io; .co.uk dropped)
        val forGithubB = CbOutsideCookieFilter.filterForUrl(mixedJar, "https://b.github.io/clip.mp4", nowSec)
        assertTrue(forGithubB.contains("secret_b"))
        assertFalse("Cross-tenant github.io cookie must NEVER leak", forGithubB.contains("secret_a"))
        assertFalse("Shared-host suffix cookie must NEVER leak", forGithubB.contains("shared_host_poison"))

        val forUkSite = CbOutsideCookieFilter.filterForUrl(mixedJar, "https://videos.example.co.uk/clip", nowSec)
        assertEquals("Bare .co.uk poison must be dropped leaving empty result", "", forUkSite)

        // 7. Unrelated distinct host-only subdomain isolation (admin.company.com != video.company.com)
        val forVideoSub = CbOutsideCookieFilter.filterForUrl(mixedJar, "https://video.company.com/play", nowSec)
        assertTrue(forVideoSub.contains("video_ok_secret"))
        assertFalse("admin.company.com cookie must NEVER leak to video.company.com", forVideoSub.contains("admin_only_secret"))
    }

    @Test
    fun cbBackgroundJs_enforcesTopLevelSitePartitionIsolationOnCookieExportForUrl() {
        val candidates = listOf(
            java.io.File("src/main/assets/cb_extension/background.js"),
            java.io.File("app/src/main/assets/cb_extension/background.js"),
        )
        val bgFile = candidates.firstOrNull { it.isFile }
        assertTrue("background.js asset must exist", bgFile != null)
        val src = bgFile!!.readText(StandardCharsets.UTF_8)

        val fnStart = src.indexOf("async function getCookieHeaderForUrl(")
        val fnEnd = src.indexOf("async function handleNativeMessage(", fnStart)
        assertTrue("getCookieHeaderForUrl function must be present", fnStart >= 0 && fnEnd > fnStart)
        val fnBody = src.substring(fnStart, fnEnd)
        val fnBodyNoComments = fnBody.replace(Regex("""//[^\n]*"""), "")

        assertFalse(
            "getCookieHeaderForUrl must NEVER query partitionKey: {} across unrelated top-level sites",
            fnBodyNoComments.contains("partitionKey: {}"),
        )
        assertTrue(
            "getCookieHeaderForUrl must scope partitioned queries to { topLevelSite: pageSite }",
            fnBody.contains("partitionKey: { topLevelSite: pageSite }"),
        )
        assertTrue(
            "getCookieHeaderForUrl must distinguish same-site from cross-site CDN requests",
            fnBody.contains("const isSameSite = targetSite === pageSite;"),
        )
        assertTrue(
            "handleNativeMessage get_cookies_for_url must forward msg.topLevelUrl",
            src.contains("msg.topLevelUrl"),
        )
    }
}
