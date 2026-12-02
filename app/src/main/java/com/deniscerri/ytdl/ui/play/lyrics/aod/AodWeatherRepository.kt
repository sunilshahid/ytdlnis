package com.deniscerri.ytdl.ui.play.lyrics.aod

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

data class AodWeatherSnapshot(
    val tempCelsius: Float,
    val weatherCode: Int,
    val isDay: Boolean,
    val cityLabel: String,
    val conditionLabel: String,
    val iconEmoji: String,
    val fetchedAtMs: Long,
) {
    fun formatTemp(useFahrenheit: Boolean): String {
        val value = if (useFahrenheit) tempCelsius * 9f / 5f + 32f else tempCelsius
        val unit = if (useFahrenheit) "°F" else "°C"
        return "${value.roundToInt()}$unit"
    }
}

data class CitySearchResult(
    val name: String,
    val country: String,
    val state: String?,
    val lat: Double,
    val lon: Double,
) {
    val displayLabel: String
        get() = listOfNotNull(
            name.takeIf { it.isNotBlank() },
            state?.takeIf { it.isNotBlank() && it != name },
            country.takeIf { it.isNotBlank() }
        ).joinToString(", ")
}

/**
 * Lightweight, dependency-free weather helper for the AOD Weather widget.
 * Uses Open-Meteo current conditions + Photon geocoding with a 5-minute in-memory cache.
 */
object AodWeatherRepository {

    private const val CACHE_TTL_MS = 5 * 60_000L
    private val cache = ConcurrentHashMap<String, AodWeatherSnapshot>()

    private fun cacheKey(lat: Double, lon: Double, cityLabel: String): String =
        String.format(Locale.US, "%.3f_%.3f_%s", lat, lon, cityLabel)

    fun peekCached(lat: Double, lon: Double, cityLabel: String): AodWeatherSnapshot? {
        if (lat.isNaN() || lon.isNaN()) return null
        return cache[cacheKey(lat, lon, cityLabel)]
    }

    suspend fun searchCities(query: String): List<CitySearchResult> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()
        runCatching {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val url = URL("https://photon.komoot.io/api/?q=$encoded&limit=6")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("User-Agent", "YTDLnis/1.9")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching emptyList()
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(body)
                val features = root.optJSONArray("features") ?: return@runCatching emptyList()
                buildList {
                    for (i in 0 until features.length()) {
                        val feat = features.optJSONObject(i) ?: continue
                        val geom = feat.optJSONObject("geometry") ?: continue
                        val coords = geom.optJSONArray("coordinates") ?: continue
                        if (coords.length() < 2) continue
                        val lon = coords.optDouble(0, Double.NaN)
                        val lat = coords.optDouble(1, Double.NaN)
                        if (lat.isNaN() || lon.isNaN()) continue
                        val props = feat.optJSONObject("properties") ?: continue
                        val name = props.optString("name").ifBlank { props.optString("city") }
                        if (name.isBlank()) continue
                        val state = props.optString("state").takeIf { it.isNotBlank() }
                        val country = props.optString("country")
                        add(CitySearchResult(name = name, country = country, state = state, lat = lat, lon = lon))
                    }
                }.distinctBy { "${it.name}_${it.country}_${it.state}" }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchWeather(
        lat: Double,
        lon: Double,
        cityLabel: String,
        forceRefresh: Boolean = false,
    ): AodWeatherSnapshot? = withContext(Dispatchers.IO) {
        if (lat.isNaN() || lon.isNaN()) return@withContext null
        val key = cacheKey(lat, lon, cityLabel)
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            cache[key]?.let { existing ->
                if (now - existing.fetchedAtMs < CACHE_TTL_MS) return@withContext existing
            }
        }
        runCatching {
            val urlStr = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code,is_day",
                lat,
                lon
            )
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("User-Agent", "YTDLnis/1.9")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching cache[key]
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(body)
                val current = root.optJSONObject("current") ?: return@runCatching cache[key]
                val tempC = current.optDouble("temperature_2m", 0.0).toFloat()
                val code = current.optInt("weather_code", 0)
                val isDay = current.optInt("is_day", 1) == 1
                val (label, emoji) = conditionForWmo(code, isDay)
                AodWeatherSnapshot(
                    tempCelsius = tempC,
                    weatherCode = code,
                    isDay = isDay,
                    cityLabel = cityLabel,
                    conditionLabel = label,
                    iconEmoji = emoji,
                    fetchedAtMs = now
                ).also { cache[key] = it }
            } finally {
                conn.disconnect()
            }
        }.getOrElse { cache[key] }
    }

    private fun conditionForWmo(code: Int, isDay: Boolean): Pair<String, String> = when (code) {
        0 -> if (isDay) "Clear" to "☀️" else "Clear night" to "🌙"
        1, 2 -> if (isDay) "Partly cloudy" to "⛅" else "Partly cloudy" to "☁️"
        3 -> "Overcast" to "☁️"
        45, 48 -> "Fog" to "🌫️"
        51, 53, 55, 56, 57 -> "Drizzle" to "🌦️"
        61, 63, 65, 66, 67, 80, 81, 82 -> "Rain" to "🌧️"
        71, 73, 75, 77, 85, 86 -> "Snow" to "❄️"
        95, 96, 99 -> "Thunderstorm" to "⛈️"
        else -> "Fair" to if (isDay) "🌤️" else "🌙"
    }
}
