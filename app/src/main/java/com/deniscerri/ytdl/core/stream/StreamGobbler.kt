package com.deniscerri.ytdl.core.stream

import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.StandardCharsets

internal class StreamGobbler(
    private val buffer: StringBuffer,
    private val stream: InputStream,
    private val maxChars: Int = DEFAULT_MAX_CHARS,
) : Thread() {
    init {
        start()
    }

    override fun run() {
        try {
            val `in`: Reader = InputStreamReader(stream, StandardCharsets.UTF_8)
            var nextChar: Int
            while (`in`.read().also { nextChar = it } != -1) {
                if (buffer.length >= maxChars) {
                    buffer.delete(0, maxChars / 4)
                }
                buffer.append(nextChar.toChar())
            }
        } catch (e: IOException) {
            Log.e(TAG, "failed to read stream", e)
        }
    }

    companion object {
        private val TAG = StreamGobbler::class.java.simpleName
        private const val DEFAULT_MAX_CHARS = 128 * 1024
    }
}