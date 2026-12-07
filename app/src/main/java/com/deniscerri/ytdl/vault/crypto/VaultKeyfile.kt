package com.deniscerri.ytdl.vault.crypto

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Optional Offline 2FA Keyfile + 12-Word Recovery Phrase engine.
 *
 * - A generated keyfile is a 32-byte high-entropy binary file (`.ytdlkey`) deterministically
 *   derived from 11 random entropy words (88 bits) + 1 SHA-256 checksum word = 12 easy English
 *   words (256-word unambiguous vocabulary).
 * - If the user loses their SD card / USB keyfile, typing the 12-word Recovery Phrase reconstructs
 *   the exact 32-byte keyfile in RAM so decryption stays 100% recoverable by the owner.
 * - Any arbitrary user-selected file can also be hashed (SHA-256) as a raw keyfile.
 */
object VaultKeyfile {

    const val KEYFILE_BYTES = 32
    const val RECOVERY_WORD_COUNT = 12
    private val KEYFILE_HKDF_SALT = "ytdlnis-vault-keyfile-v1".toByteArray(StandardCharsets.UTF_8)
    private val KEYFILE_HKDF_INFO = "ytdlnis-vault-2fa-keyfile-bytes-v1".toByteArray(StandardCharsets.UTF_8)

    data class GeneratedKeyfile(
        val keyfileBytes: ByteArray,
        val recoveryWords: List<String>,
    ) {
        val recoveryPhrase: String get() = recoveryWords.joinToString(" ")

        fun wipe() {
            keyfileBytes.fill(0)
        }
    }

    /** Generates a fresh 12-word Recovery Phrase and its deterministic 32-byte `.ytdlkey` payload. */
    fun generate(): GeneratedKeyfile {
        val entropy = VaultCryptoPrimitives.randomBytes(11)
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(entropy)
            val checksumByte = digest[0].toInt() and 0xFF
            val words = ArrayList<String>(RECOVERY_WORD_COUNT)
            for (b in entropy) {
                words.add(WORDLIST[b.toInt() and 0xFF])
            }
            words.add(WORDLIST[checksumByte])
            val keyBytes = deriveKeyfileBytesFromEntropy(entropy)
            GeneratedKeyfile(keyfileBytes = keyBytes, recoveryWords = words)
        } finally {
            entropy.fill(0)
        }
    }

    /**
     * Reconstructs the exact 32-byte keyfile from a user-entered 12-word Recovery Phrase.
     * Validates every word and the 8-bit SHA-256 checksum so typos are caught immediately.
     */
    fun recoverFromPhrase(rawPhrase: String): ByteArray? {
        val tokens = rawPhrase
            .trim()
            .lowercase(Locale.ROOT)
            .split(Regex("[\\s,\\-_;:]+"))
            .filter { it.isNotBlank() }
        if (tokens.size != RECOVERY_WORD_COUNT) return null

        val entropy = ByteArray(11)
        try {
            for (i in 0 until 11) {
                val idx = WORD_TO_INDEX[tokens[i]] ?: return null
                entropy[i] = idx.toByte()
            }
            val expectedChecksum = WORD_TO_INDEX[tokens[11]] ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest(entropy)
            val actualChecksum = digest[0].toInt() and 0xFF
            if (expectedChecksum != actualChecksum) return null
            return deriveKeyfileBytesFromEntropy(entropy)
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

    private fun deriveKeyfileBytesFromEntropy(entropy11: ByteArray): ByteArray =
        VaultCryptoPrimitives.hkdfSha256(
            ikm = entropy11,
            salt = KEYFILE_HKDF_SALT,
            info = KEYFILE_HKDF_INFO,
            outputBytes = KEYFILE_BYTES,
        )

    /** 256 unambiguous, short, phonetically distinct English words (8 bits per word). */
    val WORDLIST: Array<String> = arrayOf(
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

    private val WORD_TO_INDEX: Map<String, Int> = HashMap<String, Int>(WORDLIST.size * 2).apply {
        WORDLIST.forEachIndexed { index, word -> put(word, index) }
    }
}
