package com.deniscerri.ytdl.search

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Pure-Kotlin, zero-ML-runtime Model2Vec static embedding engine powered by the int8-quantized
 * `minishlab/potion-base-4M` asset (`assets/search/m2v_int8.bin`, 128-dim, ~3.95 MB).
 *
 * - Memory-maps the ~3.78 MB int8 embedding matrix off the Java heap via [FileChannel.map] on
 *   `assets.openFd(...)` (`noCompress += ['bin']`), with an automatic direct-buffer fallback.
 * - Lazy-loaded once on [Dispatchers.IO] on first search/index call (0 ms cold-start overhead).
 * - Implements BERT WordPiece subword tokenization (`##` continuations) matching `bge-base-en-v1.5`.
 * - Caches precomputed Settings vectors (~25 KB) in `filesDir/search_settings_vecs_v1.bin`.
 */
object SemanticSearchEngine {

    private const val TAG = "SemanticSearchEngine"
    private const val ASSET_PATH = "search/m2v_int8.bin"
    private const val MAGIC = 0x3156324D // "M2V1" little-endian
    private const val SETTINGS_CACHE_FILE = "search_settings_vecs_v2.bin"
    private const val SETTINGS_CACHE_MAGIC = 0x53563132 // "SV12"

    private val loadMutex = Mutex()
    private val settingsCacheLock = Any()

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var loadFailed: Boolean = false

    private var vocabSize: Int = 0
    private var dim: Int = 0
    private var lowercase: Boolean = true
    private var wordPiece: Boolean = true
    private var tokenToId: HashMap<String, Int> = HashMap(0)
    private var scales: FloatArray = FloatArray(0)

    /** Off-heap MappedByteBuffer (or DirectByteBuffer fallback) slice pointing directly at int8 weights. */
    private var weightBuffer: ByteBuffer? = null
    private var weightStartOffset: Int = 0

    // Precomputed setting vectors keyed by setting destinationId|key|title
    @Volatile
    private var settingsEmbeddingCache: Map<String, FloatArray>? = null

    @Volatile
    private var settingsEmbeddingFingerprint: Long = 0L

    val isReady: Boolean
        get() = loaded && !loadFailed && dim > 0 && weightBuffer != null

    suspend fun ensureLoaded(context: Context): Boolean {
        if (loaded) return !loadFailed
        return loadMutex.withLock {
            if (loaded) return@withLock !loadFailed
            withContext(Dispatchers.IO) {
                loadInternal(context.applicationContext)
            }
            !loadFailed
        }
    }

    private fun loadInternal(appContext: Context) {
        val t0 = System.currentTimeMillis()
        try {
            val mappedLoaded = runCatching { tryLoadMemoryMapped(appContext) }.getOrDefault(false)
            if (!mappedLoaded) {
                loadViaStreamDirectBuffer(appContext)
            }
            loaded = true
            loadFailed = false
            Log.d(
                TAG,
                "Loaded potion-base-4M ($vocabSize x $dim int8, mmap=$mappedLoaded) in ${System.currentTimeMillis() - t0}ms"
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to load Model2Vec asset ($ASSET_PATH): ${t.message}")
            loadFailed = true
            loaded = true
        }
    }

    /**
     * Memory-maps the uncompressed asset via `AssetFileDescriptor` + `FileChannel.map` so the
     * 3.78 MB int8 matrix stays completely off the JVM heap.
     */
    private fun tryLoadMemoryMapped(appContext: Context): Boolean {
        val afd = appContext.assets.openFd(ASSET_PATH)
        return afd.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { fis ->
                val channel = fis.channel
                val mapped = channel.map(
                    FileChannel.MapMode.READ_ONLY,
                    descriptor.startOffset,
                    descriptor.declaredLength
                ).order(ByteOrder.LITTLE_ENDIAN)

                parseHeaderAndVocabFromBuffer(mapped)
                true
            }
        }
    }

    private fun loadViaStreamDirectBuffer(appContext: Context) {
        val allBytes = appContext.assets.open(ASSET_PATH).use { it.readBytes() }
        val direct = ByteBuffer.allocateDirect(allBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        direct.put(allBytes)
        direct.flip()
        parseHeaderAndVocabFromBuffer(direct)
    }

    private fun parseHeaderAndVocabFromBuffer(buf: ByteBuffer) {
        val magic = buf.int
        require(magic == MAGIC) { "Invalid M2V asset magic: 0x${magic.toString(16)}" }
        val vSize = buf.int
        val d = buf.int
        val flags = buf.int

        val map = HashMap<String, Int>((vSize * 1.35f).toInt())
        var strBuf = ByteArray(64)
        for (i in 0 until vSize) {
            val byteLen = buf.short.toInt() and 0xFFFF
            if (byteLen > strBuf.size) strBuf = ByteArray(byteLen)
            if (byteLen > 0) {
                buf.get(strBuf, 0, byteLen)
                map[String(strBuf, 0, byteLen, Charsets.UTF_8)] = i
            }
        }

        val scaleArr = FloatArray(vSize)
        for (i in 0 until vSize) {
            scaleArr[i] = buf.float
        }

        val weightsOffset = buf.position()
        require(buf.remaining() >= vSize * d) {
            "Truncated M2V weights: remaining=${buf.remaining()} expected=${vSize * d}"
        }

        vocabSize = vSize
        dim = d
        lowercase = (flags and 1) != 0
        wordPiece = (flags and 2) != 0
        tokenToId = map
        scales = scaleArr
        weightBuffer = buf
        weightStartOffset = weightsOffset
    }

    /**
     * Encodes [text] into an L2-normalized [FloatArray] of length [dim], or `null` if the
     * engine is not loaded or no tokens matched.
     */
    fun encodeToUnitFloat(text: String): FloatArray? {
        val buf = weightBuffer ?: return null
        if (!isReady || text.isBlank()) return null
        val ids = tokenize(text)
        if (ids.isEmpty()) return null

        val d = dim
        val acc = FloatArray(d)
        val sc = scales
        val wStart = weightStartOffset
        var used = 0

        for (id in ids) {
            if (id < 0 || id >= vocabSize) continue
            val s = sc[id]
            if (s == 0f) continue
            val base = wStart + id * d
            var j = 0
            while (j < d) {
                acc[j] += buf.get(base + j).toFloat() * s
                j++
            }
            used++
        }
        if (used == 0) return null

        var normSq = 0f
        for (j in 0 until d) {
            normSq += acc[j] * acc[j]
        }
        val norm = sqrt(normSq)
        if (norm < 1e-8f) return null
        val invNorm = 1f / norm
        for (j in 0 until d) {
            acc[j] *= invNorm
        }
        return acc
    }

    /**
     * Encodes [text] into a compact 128-byte signed int8 vector for Room storage.
     * Because cosine similarity is scale-invariant, normalizing each stored vector by its own
     * `maxAbs` preserves full 8-bit dynamic range without needing an extra scale column.
     */
    fun encodeToInt8(text: String): ByteArray? {
        val vec = encodeToUnitFloat(text) ?: return null
        var maxAbs = 0f
        for (v in vec) {
            val a = abs(v)
            if (a > maxAbs) maxAbs = a
        }
        if (maxAbs < 1e-8f) return null
        val inv = 127f / maxAbs
        val out = ByteArray(vec.size)
        for (i in vec.indices) {
            out[i] = (vec[i] * inv).roundToInt().coerceIn(-127, 127).toByte()
        }
        return out
    }

    /** Cosine similarity between a unit-norm float query vector and a stored int8 vector. */
    fun cosineSimilarity(queryUnit: FloatArray, itemInt8: ByteArray): Float {
        if (queryUnit.size != itemInt8.size || queryUnit.isEmpty()) return 0f
        var dot = 0f
        var itemNormSq = 0f
        var i = 0
        val n = queryUnit.size
        while (i < n) {
            val b = itemInt8[i].toFloat()
            dot += queryUnit[i] * b
            itemNormSq += b * b
            i++
        }
        if (itemNormSq < 1e-6f) return 0f
        return dot / sqrt(itemNormSq)
    }

    /** Cosine similarity between two unit-norm float vectors. */
    fun cosineSimilarity(aUnit: FloatArray, bUnit: FloatArray): Float {
        if (aUnit.size != bUnit.size) return 0f
        var dot = 0f
        var i = 0
        val n = aUnit.size
        while (i < n) {
            dot += aUnit[i] * bUnit[i]
            i++
        }
        return dot
    }

    /**
     * Loads precomputed Settings vectors from a tiny ~25 KB binary cache in `filesDir`, or
     * computes and persists them once (<25 ms) whenever the Settings catalog changes.
     */
    fun getOrBuildSettingsVectors(
        context: Context,
        keyAndTexts: List<Pair<String, String>>,
    ): Map<String, FloatArray> {
        if (!isReady) return emptyMap()
        val fingerprint = computeSettingsFingerprint(keyAndTexts)
        val existing = settingsEmbeddingCache
        if (existing != null && settingsEmbeddingFingerprint == fingerprint) return existing

        return synchronized(settingsCacheLock) {
            val doubleCheck = settingsEmbeddingCache
            if (doubleCheck != null && settingsEmbeddingFingerprint == fingerprint) return@synchronized doubleCheck

            val cacheFile = File(context.applicationContext.filesDir, SETTINGS_CACHE_FILE)
            val fromDisk = readSettingsCache(cacheFile, fingerprint)
            if (fromDisk != null) {
                settingsEmbeddingCache = fromDisk
                settingsEmbeddingFingerprint = fingerprint
                return@synchronized fromDisk
            }

            val built = HashMap<String, FloatArray>(keyAndTexts.size * 2)
            for ((key, text) in keyAndTexts) {
                encodeToUnitFloat(text)?.let { built[key] = it }
            }
            writeSettingsCache(cacheFile, fingerprint, built)
            settingsEmbeddingCache = built
            settingsEmbeddingFingerprint = fingerprint
            built
        }
    }

    fun invalidateSettingsCache(context: Context) {
        synchronized(settingsCacheLock) {
            settingsEmbeddingCache = null
            settingsEmbeddingFingerprint = 0L
            val cacheFile = File(context.applicationContext.filesDir, SETTINGS_CACHE_FILE)
            runCatching {
                com.deniscerri.ytdl.vault.VaultStorage.overwriteAndDelete(cacheFile, renameAfterZero = false)
            }
        }
    }

    private fun computeSettingsFingerprint(keyAndTexts: List<Pair<String, String>>): Long {
        var h = 1125899906842597L
        h = 31L * h + dim
        h = 31L * h + keyAndTexts.size
        for ((k, t) in keyAndTexts) {
            h = 31L * h + k.hashCode()
            h = 31L * h + t.hashCode()
        }
        return h
    }

    private fun readSettingsCache(file: File, expectedFingerprint: Long): Map<String, FloatArray>? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(file), 16384)).use { dis ->
                if (dis.readInt() != SETTINGS_CACHE_MAGIC) return null
                if (dis.readLong() != expectedFingerprint) return null
                val cachedDim = dis.readInt()
                if (cachedDim != dim) return null
                val count = dis.readInt()
                val out = HashMap<String, FloatArray>(count * 2)
                val qRow = ByteArray(cachedDim)
                for (i in 0 until count) {
                    val key = dis.readUTF()
                    dis.readFully(qRow)
                    val vec = FloatArray(cachedDim)
                    var normSq = 0f
                    for (j in 0 until cachedDim) {
                        val f = qRow[j].toFloat()
                        vec[j] = f
                        normSq += f * f
                    }
                    val inv = if (normSq > 1e-6f) 1f / sqrt(normSq) else 0f
                    for (j in 0 until cachedDim) vec[j] *= inv
                    out[key] = vec
                }
                out
            }
        }.getOrNull()
    }

    private fun writeSettingsCache(
        file: File,
        fingerprint: Long,
        vectors: Map<String, FloatArray>,
    ) {
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 16384)).use { dos ->
                dos.writeInt(SETTINGS_CACHE_MAGIC)
                dos.writeLong(fingerprint)
                dos.writeInt(dim)
                dos.writeInt(vectors.size)
                val qRow = ByteArray(dim)
                for ((key, vec) in vectors) {
                    dos.writeUTF(key)
                    var maxAbs = 0f
                    for (v in vec) {
                        val a = abs(v)
                        if (a > maxAbs) maxAbs = a
                    }
                    val inv = if (maxAbs > 1e-8f) 127f / maxAbs else 0f
                    for (j in 0 until dim) {
                        qRow[j] = (vec[j] * inv).roundToInt().coerceIn(-127, 127).toByte()
                    }
                    dos.write(qRow)
                }
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    /**
     * BERT-compatible pre-tokenization + greedy longest-match WordPiece subword splitting.
     */
    private fun tokenize(raw: String): IntArray {
        val cleaned = if (lowercase) raw.lowercase(Locale.ROOT) else raw
        val words = splitPreTokens(cleaned)
        if (words.isEmpty()) return IntArray(0)

        val map = tokenToId
        val ids = ArrayList<Int>(words.size * 2)

        for (word in words) {
            val whole = map[word]
            if (whole != null) {
                ids.add(whole)
                continue
            }
            if (!wordPiece || word.length > 48) continue

            var start = 0
            val len = word.length
            val subIds = ArrayList<Int>(4)
            while (start < len) {
                var end = len
                var foundId = -1
                while (start < end) {
                    val piece = if (start == 0) {
                        word.substring(start, end)
                    } else {
                        "##" + word.substring(start, end)
                    }
                    val id = map[piece]
                    if (id != null) {
                        foundId = id
                        break
                    }
                    end--
                }
                if (foundId == -1) break
                subIds.add(foundId)
                start = end
            }
            if (subIds.isNotEmpty()) {
                ids.addAll(subIds)
            }
        }
        return ids.toIntArray()
    }

    private fun splitPreTokens(text: String): List<String> {
        val out = ArrayList<String>(16)
        val sb = StringBuilder(24)
        for (ch in text) {
            if (ch.isLetterOrDigit()) {
                sb.append(ch)
            } else if (sb.isNotEmpty()) {
                out.add(sb.toString())
                sb.setLength(0)
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }
}
