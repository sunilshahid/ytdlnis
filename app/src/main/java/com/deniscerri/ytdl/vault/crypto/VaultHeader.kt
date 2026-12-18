package com.deniscerri.ytdl.vault.crypto

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import javax.crypto.AEADBadTagException

/**
 * 84-byte binary header for vault video containers:
 *
 * **Version `0x0005` (Default — Opaque Encrypted Header + 1 MiB Padded GCM Chunks):**
 * Zero plaintext ASCII magic, zero plaintext payload length — looks indistinguishable from
 * 84 bytes of uniform random noise on disk:
 * - `[0..15]`  (16B): `fileSalt` (random)
 * - `[16..27]` (12B): `headerIv` (random)
 * - `[28..83]` (56B): `AES-256-GCM(headerKey, headerIv, inner40, AAD = "ytdlnis-vault-hdr-v5" || fileSalt)`
 *   where `inner40` = `[2B version=0x0005][16B baseNonce][4B chunkSize][8B payloadLength][10B random pad]`
 *
 * **Legacy Versions `0x0002` / `0x0004` (`"YTVLT2"` plaintext header + HMAC-SHA256):**
 * Kept read-compatible for previously encrypted vault containers.
 */
data class VaultHeader(
    val version: Int,
    val fileSalt: ByteArray,
    val baseNonce: ByteArray,
    val chunkSize: Int,
    val payloadLength: Long,
    val headerMac: ByteArray
) {
    fun deriveItemKey(rootKey: ByteArray, uuid: String): ByteArray =
        VaultCryptoPrimitives.hkdfSha256(
            ikm = rootKey,
            salt = fileSalt,
            info = "ytdlnis-vault-item-v1:$uuid"
        )

    fun expectedFileLength(): Long = expectedFileLength(version, chunkSize, payloadLength)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VaultHeader) return false
        return version == other.version &&
            chunkSize == other.chunkSize &&
            payloadLength == other.payloadLength &&
            fileSalt.contentEquals(other.fileSalt) &&
            baseNonce.contentEquals(other.baseNonce) &&
            headerMac.contentEquals(other.headerMac)
    }

    override fun hashCode(): Int {
        var result = version
        result = 31 * result + fileSalt.contentHashCode()
        result = 31 * result + baseNonce.contentHashCode()
        result = 31 * result + chunkSize
        result = 31 * result + payloadLength.hashCode()
        result = 31 * result + headerMac.contentHashCode()
        return result
    }

    companion object {
        val MAGIC: ByteArray = "YTVLT2".toByteArray(StandardCharsets.US_ASCII)
        const val HEADER_SIZE = 84
        const val MAC_INPUT_LENGTH = 52
        const val VERSION_GCM_CHUNKS = 0x0002
        /** Authenticated 64 KiB AES-256-GCM chunks + cryptographic random tail padding to a 1 MiB boundary. */
        const val VERSION_GCM_CHUNKS_PADDED = 0x0004
        /**
         * Opaque AES-256-GCM encrypted 84-byte header (no ASCII magic, no plaintext payload length)
         * + authenticated 64 KiB AES-256-GCM chunks + 1 MiB cryptographic random tail padding.
         */
        const val VERSION_GCM_CHUNKS_OPAQUE_V5 = 0x0005
        const val PADDING_BOUNDARY_BYTES = 1_048_576L // 1 MiB

        private val V5_HEADER_AAD_PREFIX = "ytdlnis-vault-hdr-v5".toByteArray(StandardCharsets.UTF_8)
        private const val V5_INNER_PLAIN_BYTES = 40
        /** Cap payload length well below Long.MAX_VALUE so chunk/tag/padding arithmetic can never wrap. */
        const val MAX_PAYLOAD_BYTES = 1L shl 50 // 1 PiB

        /**
         * Legacy AES-256-CTR marker. Kept only for reference by older documentation; no code path
         * in this app ever writes a CTR container (all ingestion forces authenticated GCM), and
         * CTR payloads carry no per-chunk authentication, so decryption of `0x0003` is rejected.
         */
        @Deprecated("Legacy unauthenticated container format; never written and rejected on read.")
        const val VERSION_CTR = 0x0003
        const val DEFAULT_CHUNK_SIZE = 65_536

        fun isAuthenticatedGcmVersion(version: Int): Boolean =
            version == VERSION_GCM_CHUNKS ||
                version == VERSION_GCM_CHUNKS_PADDED ||
                version == VERSION_GCM_CHUNKS_OPAQUE_V5

        fun isPaddedGcmVersion(version: Int): Boolean =
            version == VERSION_GCM_CHUNKS_PADDED || version == VERSION_GCM_CHUNKS_OPAQUE_V5

        fun expectedFileLength(version: Int, chunkSize: Int, payloadLength: Long): Long {
            require(payloadLength in 0L..MAX_PAYLOAD_BYTES) {
                "Invalid vault payload length: $payloadLength"
            }
            require(chunkSize > 0) { "Invalid vault chunk size: $chunkSize" }
            require(isAuthenticatedGcmVersion(version)) {
                "Unsupported vault container version: $version"
            }
            val chunks = if (payloadLength == 0L) {
                0L
            } else {
                ((payloadLength - 1L) / chunkSize.toLong()) + 1L
            }
            val rawLength = HEADER_SIZE + payloadLength + (chunks * VaultCryptoPrimitives.GCM_TAG_BYTES)
            return if (isPaddedGcmVersion(version)) {
                val rem = rawLength % PADDING_BOUNDARY_BYTES
                if (rem == 0L) rawLength else rawLength + (PADDING_BOUNDARY_BYTES - rem)
            } else {
                rawLength
            }
        }

        fun serializeWithMac(
            rootKey: ByteArray,
            version: Int = VERSION_GCM_CHUNKS_OPAQUE_V5,
            fileSalt: ByteArray,
            baseNonce: ByteArray,
            chunkSize: Int = DEFAULT_CHUNK_SIZE,
            payloadLength: Long
        ): ByteArray {
            require(fileSalt.size == 16)
            require(baseNonce.size == 16)
            require(chunkSize == DEFAULT_CHUNK_SIZE)
            require(payloadLength >= 0L)
            // Ingestion (Flow A + Flow B) only ever writes AES-256-GCM containers; refuse to
            // serialize anything else (the legacy CTR layout has no payload authentication).
            require(isAuthenticatedGcmVersion(version)) {
                "Unsupported vault container version: $version"
            }

            if (version == VERSION_GCM_CHUNKS_OPAQUE_V5) {
                val headerIv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
                val pad = VaultCryptoPrimitives.randomBytes(10)
                val innerBuf = ByteBuffer.allocate(V5_INNER_PLAIN_BYTES).apply {
                    putShort(version.toShort())
                    put(baseNonce)
                    putInt(chunkSize)
                    putLong(payloadLength)
                    put(pad)
                }
                val innerBytes = innerBuf.array()
                val headerKey = VaultCryptoPrimitives.hkdfSha256(
                    ikm = rootKey,
                    salt = fileSalt,
                    info = "ytdlnis-vault-hdr-v5"
                )
                val aad = buildV5HeaderAad(fileSalt)
                return try {
                    val ct = VaultCryptoPrimitives.encryptGcm(headerKey, headerIv, innerBytes, aad)
                    // 16B fileSalt + 12B headerIv + 56B (40B inner + 16B tag) = 84B == HEADER_SIZE
                    ByteArray(HEADER_SIZE).apply {
                        System.arraycopy(fileSalt, 0, this, 0, 16)
                        System.arraycopy(headerIv, 0, this, 16, VaultCryptoPrimitives.GCM_IV_BYTES)
                        System.arraycopy(ct, 0, this, 16 + VaultCryptoPrimitives.GCM_IV_BYTES, ct.size)
                    }
                } finally {
                    innerBytes.fill(0)
                    headerKey.fill(0)
                }
            }

            val buf = ByteBuffer.allocate(HEADER_SIZE)
            buf.put(MAGIC)
            buf.putShort(version.toShort())
            buf.put(fileSalt)
            buf.put(baseNonce)
            buf.putInt(chunkSize)
            buf.putLong(payloadLength)

            val bytes = buf.array()
            val headerKey = VaultCryptoPrimitives.hkdfSha256(
                ikm = rootKey,
                salt = fileSalt,
                info = "ytdlnis-vault-header-v1"
            )
            try {
                val mac = VaultCryptoPrimitives.hmacSha256(headerKey, bytes, 0, MAC_INPUT_LENGTH)
                System.arraycopy(mac, 0, bytes, MAC_INPUT_LENGTH, 32)
                return bytes
            } finally {
                headerKey.fill(0)
            }
        }

        private fun buildV5HeaderAad(fileSalt: ByteArray): ByteArray =
            ByteArray(V5_HEADER_AAD_PREFIX.size + fileSalt.size).apply {
                System.arraycopy(V5_HEADER_AAD_PREFIX, 0, this, 0, V5_HEADER_AAD_PREFIX.size)
                System.arraycopy(fileSalt, 0, this, V5_HEADER_AAD_PREFIX.size, fileSalt.size)
            }

        @Throws(IOException::class, SecurityException::class)
        fun readAndVerify(file: File, rootKey: ByteArray): VaultHeader {
            if (!file.exists()) throw IOException("Vault file does not exist: ${file.name}")
            val actualLength = file.length()
            if (actualLength < HEADER_SIZE) {
                throw SecurityException("Corrupt vault container (truncated header)")
            }

            val headerBytes = ByteArray(HEADER_SIZE)
            RandomAccessFile(file, "r").use { raf ->
                raf.readFully(headerBytes)
            }
            return parseAndVerify(headerBytes, actualLength, rootKey)
        }

        @Throws(SecurityException::class)
        fun parseAndVerify(headerBytes: ByteArray, fileLength: Long?, rootKey: ByteArray): VaultHeader {
            if (headerBytes.size != HEADER_SIZE) {
                throw SecurityException("Invalid vault header length")
            }

            var hasLegacyMagic = true
            for (i in MAGIC.indices) {
                if (headerBytes[i] != MAGIC[i]) {
                    hasLegacyMagic = false
                    break
                }
            }

            if (!hasLegacyMagic) {
                return parseAndVerifyOpaqueV5(headerBytes, fileLength, rootKey)
            }

            val buf = ByteBuffer.wrap(headerBytes)
            buf.position(MAGIC.size)
            val version = buf.short.toInt() and 0xFFFF
            // Only authenticated AES-256-GCM layouts are accepted.
            if (!isAuthenticatedGcmVersion(version)) {
                throw SecurityException("Unsupported vault container version: $version")
            }
            val fileSalt = ByteArray(16).also { buf.get(it) }
            val baseNonce = ByteArray(16).also { buf.get(it) }
            val chunkSize = buf.int
            val payloadLength = buf.long
            val storedMac = ByteArray(32).also { buf.get(it) }

            // Authenticate before trusting chunkSize or payloadLength.
            val headerKey = VaultCryptoPrimitives.hkdfSha256(
                ikm = rootKey,
                salt = fileSalt,
                info = "ytdlnis-vault-header-v1"
            )
            val computedMac = try {
                VaultCryptoPrimitives.hmacSha256(headerKey, headerBytes, 0, MAC_INPUT_LENGTH)
            } finally {
                headerKey.fill(0)
            }
            if (!VaultCryptoPrimitives.constantTimeEquals(storedMac, computedMac)) {
                throw SecurityException("Vault header MAC verification failed (wrong key or tampered file)")
            }

            if (chunkSize != DEFAULT_CHUNK_SIZE) {
                throw SecurityException("Unsupported vault chunk size: $chunkSize")
            }
            if (payloadLength < 0L) {
                throw SecurityException("Negative payload length in header")
            }
            if (fileLength != null) {
                val expected = expectedFileLength(version, chunkSize, payloadLength)
                if (fileLength != expected) {
                    throw AEADBadTagException("Vault payload size mismatch: expected=$expected actual=$fileLength")
                }
            }
            return VaultHeader(
                version = version,
                fileSalt = fileSalt,
                baseNonce = baseNonce,
                chunkSize = chunkSize,
                payloadLength = payloadLength,
                headerMac = storedMac
            )
        }

        @Throws(SecurityException::class)
        private fun parseAndVerifyOpaqueV5(
            headerBytes: ByteArray,
            fileLength: Long?,
            rootKey: ByteArray
        ): VaultHeader {
            val fileSalt = headerBytes.copyOfRange(0, 16)
            val headerIv = headerBytes.copyOfRange(16, 16 + VaultCryptoPrimitives.GCM_IV_BYTES)
            val ctWithTag = headerBytes.copyOfRange(16 + VaultCryptoPrimitives.GCM_IV_BYTES, HEADER_SIZE)
            val headerKey = VaultCryptoPrimitives.hkdfSha256(
                ikm = rootKey,
                salt = fileSalt,
                info = "ytdlnis-vault-hdr-v5"
            )
            val aad = buildV5HeaderAad(fileSalt)
            val inner = try {
                VaultCryptoPrimitives.decryptGcm(headerKey, headerIv, ctWithTag, aad)
            } catch (_: Throwable) {
                throw SecurityException("Vault v5 header authentication failed (wrong key or tampered file)")
            } finally {
                headerKey.fill(0)
            }
            try {
                if (inner.size != V5_INNER_PLAIN_BYTES) {
                    throw SecurityException("Invalid v5 header payload size")
                }
                val buf = ByteBuffer.wrap(inner)
                val version = buf.short.toInt() and 0xFFFF
                if (version != VERSION_GCM_CHUNKS_OPAQUE_V5) {
                    throw SecurityException("Unsupported opaque vault container version: $version")
                }
                val baseNonce = ByteArray(16).also { buf.get(it) }
                val chunkSize = buf.int
                val payloadLength = buf.long
                if (chunkSize != DEFAULT_CHUNK_SIZE) {
                    throw SecurityException("Unsupported vault chunk size: $chunkSize")
                }
                if (payloadLength < 0L) {
                    throw SecurityException("Negative payload length in header")
                }
                if (fileLength != null) {
                    val expected = expectedFileLength(version, chunkSize, payloadLength)
                    if (fileLength != expected) {
                        throw AEADBadTagException("Vault payload size mismatch: expected=$expected actual=$fileLength")
                    }
                }
                val tag = ctWithTag.copyOfRange(ctWithTag.size - VaultCryptoPrimitives.GCM_TAG_BYTES, ctWithTag.size)
                return VaultHeader(
                    version = version,
                    fileSalt = fileSalt,
                    baseNonce = baseNonce,
                    chunkSize = chunkSize,
                    payloadLength = payloadLength,
                    headerMac = tag
                )
            } finally {
                inner.fill(0)
            }
        }
    }
}
