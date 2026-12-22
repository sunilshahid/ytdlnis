package com.deniscerri.ytdl.vault.crypto

import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Optional Offline 2FA Keyfile + 12-Word Recovery Phrase engine.
 *
 * - A generated keyfile is a 32-byte high-entropy binary file (`.ytdlkey`) deterministically
 *   derived from 128 bits of cryptographic entropy + 4-bit SHA-256 checksum encoded across
 *   12 words from the standard 2048-word BIP-39 English wordlist (11 bits per word).
 * - If the user loses their SD card / USB keyfile, typing the 12-word Recovery Phrase reconstructs
 *   the exact 32-byte keyfile in RAM so decryption stays 100% recoverable by the owner.
 * - Legacy 256-word (88-bit) recovery phrases remain transparently supported on [recoverFromPhrase].
 * - Any arbitrary user-selected file can also be hashed (SHA-256) as a raw keyfile.
 */
object VaultKeyfile {

    const val KEYFILE_BYTES = 32
    const val RECOVERY_WORD_COUNT = 12
    private val KEYFILE_HKDF_SALT_V2 = "ytdlnis-vault-keyfile-v2".toByteArray(StandardCharsets.UTF_8)
    private val KEYFILE_HKDF_INFO_V2 = "ytdlnis-vault-2fa-keyfile-bytes-v2".toByteArray(StandardCharsets.UTF_8)
    private val KEYFILE_HKDF_SALT_V1 = "ytdlnis-vault-keyfile-v1".toByteArray(StandardCharsets.UTF_8)
    private val KEYFILE_HKDF_INFO_V1 = "ytdlnis-vault-2fa-keyfile-bytes-v1".toByteArray(StandardCharsets.UTF_8)
    private val RECOVERY_HKDF_SALT_V1 = "ytdlnis-vault-master-recovery-v1".toByteArray(StandardCharsets.UTF_8)
    private val RECOVERY_HKDF_INFO_V1 = "ytdlnis-vault-master-recovery-key-v1".toByteArray(StandardCharsets.UTF_8)

    data class GeneratedKeyfile(
        val keyfileBytes: ByteArray,
        val recoverySecretBytes: ByteArray,
        val recoveryWords: List<String>,
    ) {
        val recoveryPhrase: String get() = recoveryWords.joinToString(" ")

        fun wipe() {
            keyfileBytes.fill(0)
            recoverySecretBytes.fill(0)
        }
    }

    data class RecoveredMasterPhrase(
        val recoverySecretBytes: ByteArray,
        val keyfileBytes: ByteArray,
    ) {
        fun wipe() {
            recoverySecretBytes.fill(0)
            keyfileBytes.fill(0)
        }
    }

    /** Generates a fresh 12-word (128-bit) Recovery Phrase and its deterministic 32-byte `.ytdlkey` payload. */
    fun generate(): GeneratedKeyfile {
        val entropy = VaultCryptoPrimitives.randomBytes(16)
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(entropy)
            val checksum4 = (digest[0].toInt() ushr 4) and 0x0F
            val words = ArrayList<String>(RECOVERY_WORD_COUNT)
            for (w in 0 until RECOVERY_WORD_COUNT) {
                var idx = 0
                for (bitOffset in 0 until 11) {
                    val globalBit = w * 11 + bitOffset
                    val bit = if (globalBit < 128) {
                        val byteIdx = globalBit ushr 3
                        val bitInByte = 7 - (globalBit and 7)
                        (entropy[byteIdx].toInt() ushr bitInByte) and 1
                    } else {
                        val csBit = 3 - (globalBit - 128)
                        (checksum4 ushr csBit) and 1
                    }
                    idx = (idx shl 1) or bit
                }
                words.add(WORDLIST[idx])
            }
            val keyBytes = deriveKeyfileBytesFromEntropy16(entropy)
            val recoveryBytes = deriveRecoverySecretFromEntropy16(entropy)
            GeneratedKeyfile(
                keyfileBytes = keyBytes,
                recoverySecretBytes = recoveryBytes,
                recoveryWords = words,
            )
        } finally {
            entropy.fill(0)
        }
    }

    /**
     * Reconstructs the exact 32-byte keyfile from a user-entered 12-word Recovery Phrase.
     * Supports current 2048-word (128-bit) phrases and falls back to legacy 256-word (88-bit) phrases.
     */
    fun recoverFromPhrase(rawPhrase: String): ByteArray? {
        val tokens = rawPhrase
            .trim()
            .lowercase(Locale.ROOT)
            .split(Regex("[\\s,\\-_;:]+"))
            .filter { it.isNotBlank() }
        if (tokens.size != RECOVERY_WORD_COUNT) return null
        return recoverV2Bip39(tokens) ?: recoverLegacyV1(tokens)
    }

    /**
     * Recovers both the domain-separated Master Recovery secret (for Forgot Password recovery)
     * and the 2FA Keyfile bytes from a 12-word BIP-39 Recovery Phrase without allocating an
     * immutable String for the full phrase.
     */
    fun recoverMasterKeyFromPhraseChars(rawPhraseChars: CharArray): RecoveredMasterPhrase? {
        val tokens = tokenizeChars(rawPhraseChars)
        if (tokens.size != RECOVERY_WORD_COUNT) return null
        val entropy = extractV2Bip39Entropy16(tokens) ?: return null
        return try {
            RecoveredMasterPhrase(
                recoverySecretBytes = deriveRecoverySecretFromEntropy16(entropy),
                keyfileBytes = deriveKeyfileBytesFromEntropy16(entropy),
            )
        } finally {
            entropy.fill(0)
        }
    }

    /** Convenience overload for JVM unit tests and callers holding a String phrase. */
    fun recoverMasterKeyFromPhrase(rawPhrase: String): RecoveredMasterPhrase? {
        val chars = rawPhrase.toCharArray()
        return try {
            recoverMasterKeyFromPhraseChars(chars)
        } finally {
            chars.fill('\u0000')
        }
    }

    /** CharArray overload so callers can zeroize recovery phrase buffers immediately after recovery. */
    fun recoverFromPhraseChars(rawPhraseChars: CharArray): ByteArray? {
        val tokens = tokenizeChars(rawPhraseChars)
        if (tokens.size != RECOVERY_WORD_COUNT) return null
        return recoverV2Bip39(tokens) ?: recoverLegacyV1(tokens)
    }

    internal fun isRecoveryWord(word: String, allowLegacy: Boolean): Boolean =
        word in WORD_TO_INDEX || (allowLegacy && word in LEGACY_WORD_TO_INDEX)

    internal fun tokenizeChars(rawPhraseChars: CharArray): List<String> {
        val tokens = ArrayList<String>(RECOVERY_WORD_COUNT)
        val cur = StringBuilder()
        try {
            for (ch in rawPhraseChars) {
                val isSep = ch.isWhitespace() || ch == ',' || ch == '-' || ch == '_' || ch == ';' || ch == ':'
                if (isSep) {
                    if (cur.isNotEmpty()) {
                        tokens.add(cur.toString().lowercase(Locale.ROOT))
                        wipeStringBuilder(cur)
                    }
                } else {
                    cur.append(ch)
                }
            }
            if (cur.isNotEmpty()) {
                tokens.add(cur.toString().lowercase(Locale.ROOT))
                wipeStringBuilder(cur)
            }
            return tokens
        } finally {
            wipeStringBuilder(cur)
        }
    }

    private fun wipeStringBuilder(sb: StringBuilder) {
        for (i in 0 until sb.length) {
            sb.setCharAt(i, '\u0000')
        }
        sb.setLength(0)
    }

    /**
     * Returns true iff [rawPhraseChars] parses as a syntactically valid 12-word BIP-39 phrase
     * (12 wordlist words + valid 4-bit SHA-256 checksum) without counting a failed unlock attempt.
     */
    fun isValidBip39PhraseChars(rawPhraseChars: CharArray): Boolean {
        val tokens = tokenizeChars(rawPhraseChars)
        if (tokens.size != RECOVERY_WORD_COUNT) return false
        val entropy = extractV2Bip39Entropy16(tokens) ?: return false
        entropy.fill(0)
        return true
    }

    private fun extractV2Bip39Entropy16(tokens: List<String>): ByteArray? {
        val entropy = ByteArray(16)
        var ok = false
        try {
            var extractedChecksum = 0
            for (w in 0 until RECOVERY_WORD_COUNT) {
                val idx = WORD_TO_INDEX[tokens[w]] ?: return null
                for (bitOffset in 0 until 11) {
                    val globalBit = w * 11 + bitOffset
                    val bit = (idx ushr (10 - bitOffset)) and 1
                    if (globalBit < 128) {
                        val byteIdx = globalBit ushr 3
                        val bitInByte = 7 - (globalBit and 7)
                        if (bit == 1) {
                            entropy[byteIdx] = (entropy[byteIdx].toInt() or (1 shl bitInByte)).toByte()
                        }
                    } else {
                        extractedChecksum = (extractedChecksum shl 1) or bit
                    }
                }
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(entropy)
            val expectedChecksum = (digest[0].toInt() ushr 4) and 0x0F
            if (extractedChecksum != expectedChecksum) return null
            ok = true
            return entropy
        } finally {
            if (!ok) entropy.fill(0)
        }
    }

    private fun recoverV2Bip39(tokens: List<String>): ByteArray? {
        val entropy = extractV2Bip39Entropy16(tokens) ?: return null
        return try {
            deriveKeyfileBytesFromEntropy16(entropy)
        } finally {
            entropy.fill(0)
        }
    }

    private fun recoverLegacyV1(tokens: List<String>): ByteArray? {
        val entropy = ByteArray(11)
        try {
            for (i in 0 until 11) {
                val idx = LEGACY_WORD_TO_INDEX[tokens[i]] ?: return null
                entropy[i] = idx.toByte()
            }
            val expectedChecksum = LEGACY_WORD_TO_INDEX[tokens[11]] ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest(entropy)
            val actualChecksum = digest[0].toInt() and 0xFF
            if (expectedChecksum != actualChecksum) return null
            return deriveKeyfileBytesFromEntropy11(entropy)
        } finally {
            entropy.fill(0)
        }
    }

    /** Normalizes any raw keyfile bytes (32-byte `.ytdlkey` or arbitrary file) into a 32-byte secret. */
    fun normalizeKeyfileBytes(rawBytes: ByteArray): ByteArray {
        require(rawBytes.isNotEmpty()) { "Keyfile is empty" }
        return if (rawBytes.size == KEYFILE_BYTES) {
            rawBytes.copyOf()
        } else {
            MessageDigest.getInstance("SHA-256").digest(rawBytes)
        }
    }

    /**
     * Streams an arbitrary keyfile [InputStream] with constant 8 KiB RAM (never OOMing on large
     * files and guaranteeing identical 32-byte derivation across all Vault activities):
     * - If the stream is exactly 32 bytes (`.ytdlkey`), returns those exact 32 bytes.
     * - Otherwise hashes the entire stream via SHA-256 (returns `null` if empty).
     */
    fun normalizeKeyfileStream(input: InputStream): ByteArray? {
        val firstChunk = ByteArray(KEYFILE_BYTES + 1)
        val streamBuf = ByteArray(8 * 1024)
        try {
            var initialRead = 0
            while (initialRead < firstChunk.size) {
                val n = input.read(firstChunk, initialRead, firstChunk.size - initialRead)
                if (n < 0) break
                initialRead += n
            }
            if (initialRead == 0) return null
            if (initialRead == KEYFILE_BYTES) {
                return firstChunk.copyOf(KEYFILE_BYTES)
            }
            val sha = MessageDigest.getInstance("SHA-256")
            sha.update(firstChunk, 0, initialRead)
            while (true) {
                val n = input.read(streamBuf)
                if (n < 0) break
                if (n > 0) sha.update(streamBuf, 0, n)
            }
            return sha.digest()
        } finally {
            firstChunk.fill(0)
            streamBuf.fill(0)
        }
    }

    private fun deriveKeyfileBytesFromEntropy16(entropy16: ByteArray): ByteArray =
        VaultCryptoPrimitives.hkdfSha256(
            ikm = entropy16,
            salt = KEYFILE_HKDF_SALT_V2,
            info = KEYFILE_HKDF_INFO_V2,
            outputBytes = KEYFILE_BYTES,
        )

    private fun deriveRecoverySecretFromEntropy16(entropy16: ByteArray): ByteArray =
        VaultCryptoPrimitives.hkdfSha256(
            ikm = entropy16,
            salt = RECOVERY_HKDF_SALT_V1,
            info = RECOVERY_HKDF_INFO_V1,
            outputBytes = KEYFILE_BYTES,
        )

    private fun deriveKeyfileBytesFromEntropy11(entropy11: ByteArray): ByteArray =
        VaultCryptoPrimitives.hkdfSha256(
            ikm = entropy11,
            salt = KEYFILE_HKDF_SALT_V1,
            info = KEYFILE_HKDF_INFO_V1,
            outputBytes = KEYFILE_BYTES,
        )

    /** Standard 2048-word BIP-39 English wordlist (11 bits per word, 128-bit entropy across 12 words). */
    val WORDLIST: Array<String> get() = VaultWordlist.WORDS_2048

    private val WORD_TO_INDEX: Map<String, Int> = HashMap<String, Int>(VaultWordlist.WORDS_2048.size * 2).apply {
        VaultWordlist.WORDS_2048.forEachIndexed { index, word -> put(word, index) }
    }

    /** Legacy 256-word vocabulary retained exclusively for recovering pre-v2 recovery phrases. */
    private val LEGACY_WORDLIST: Array<String> = arrayOf(
        "acorn", "actor", "adapt", "agent", "agree", "ahead", "alarm", "album",
        "alert", "alien", "alive", "allow", "alpha", "amber", "amend", "angel",
        "angle", "ankle", "apple", "apron", "arena", "armor", "arrow", "asset",
        "atlas", "atom", "attic", "audio", "avoid", "awake", "award", "badge",
        "baker", "balm", "bamboo", "banjo", "barge", "basil", "basin", "beach",
        "beard", "beast", "begin", "bench", "berry", "bevel", "birch", "bison",
        "blade", "blank", "blast", "blaze", "blend", "bless", "blink", "bliss",
        "block", "bloom", "board", "boast", "bonus", "boost", "booth", "boxer",
        "brace", "brain", "brand", "brass", "brave", "bread", "brick", "bride",
        "brief", "bring", "brisk", "broad", "brook", "broom", "brush", "buddy",
        "build", "cabin", "cable", "cactus", "camel", "canal", "candy", "canoe",
        "canon", "caper", "cargo", "carol", "carry", "carve", "cedar", "chain",
        "chair", "chalk", "champ", "charm", "chart", "chase", "check", "cheek",
        "chess", "chest", "chief", "chili", "chime", "china", "choir", "chord",
        "cider", "cigar", "civic", "claim", "clamp", "clash", "clasp", "clean",
        "clear", "clerk", "click", "cliff", "climb", "cloak", "clock", "clone",
        "cloud", "clove", "clown", "coach", "coast", "cobra", "cocoa", "comet",
        "comic", "coral", "couch", "court", "craft", "crane", "crate", "cream",
        "creek", "crest", "crisp", "crown", "crush", "crust", "cubic", "curry",
        "curve", "cycle", "dairy", "daisy", "dance", "datum", "debut", "delta",
        "denim", "depot", "depth", "derby", "diner", "disco", "ditch", "diver",
        "dodge", "donor", "donut", "draft", "drain", "drake", "drama", "drape",
        "dream", "dress", "drift", "drill", "drink", "drive", "drone", "droop",
        "dryer", "dunes", "dusty", "dwarf", "eagle", "early", "earth", "easel",
        "ebony", "edges", "eight", "elbow", "elder", "elect", "elite", "ember",
        "empty", "enjoy", "enter", "entry", "equal", "equip", "erase", "essay",
        "ethic", "evade", "event", "every", "exact", "exile", "extra", "fable",
        "facet", "fairy", "faith", "fancy", "farce", "feast", "fence", "ferry",
        "fetch", "fever", "fiber", "field", "fiery", "fifth", "fifty", "flame",
        "flank", "flare", "flash", "flask", "fleet", "flesh", "flick", "fling",
        "flint", "float", "flock", "flood", "floor", "flora", "floss", "flour",
        "flute", "focal", "focus", "foggy", "force", "forge", "forum", "fossil"
    )

    private val LEGACY_WORD_TO_INDEX: Map<String, Int> = HashMap<String, Int>(LEGACY_WORDLIST.size * 2).apply {
        LEGACY_WORDLIST.forEachIndexed { index, word -> put(word, index) }
    }
}
