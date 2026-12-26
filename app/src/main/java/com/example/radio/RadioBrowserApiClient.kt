package com.example.radio

import android.util.Log
import com.example.data.model.RadioCategory
import com.example.data.model.RadioStation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * عميل الوصول إلى مكتبة الراديو المفتوحة العالمية (Radio Browser API)
 * يتيح البحث والتصفح المباشر لمحطات Radio-Browser. لا يفترض هذا العميل إجمالي عدد ثابت للمحطات.
 */
object RadioBrowserApiClient {

    private const val TAG = "RadioBrowserClient"
    
    // مرايا خوادم راديو براوزر لضمان العمل الدائم 100%
    private val SERVERS = listOf(
        "https://de1.api.radio-browser.info",
        "https://nl1.api.radio-browser.info",
        "https://at1.api.radio-browser.info"
    )

    @Volatile private var currentServerIndex = 0

    private fun getBaseUrl(): String {
        return SERVERS[currentServerIndex % SERVERS.size]
    }

    suspend fun searchStations(query: String, limit: Int = 150, offset: Int = 0): List<RadioStation> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val endpoint = "${getBaseUrl()}/json/stations/search?name=$encoded&limit=$limit&offset=$offset&order=clickcount&reverse=true"
        fetchAndParse(endpoint, query)
    }

    suspend fun getStationsByCountry(country: String, limit: Int = 250, offset: Int = 0): List<RadioStation> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(country.trim(), "UTF-8")
        val endpoint = "${getBaseUrl()}/json/stations/bycountry/$encoded?limit=$limit&offset=$offset&order=clickcount&reverse=true"
        fetchAndParse(endpoint, country)
    }

    suspend fun getStationsByTag(tag: String, limit: Int = 250, offset: Int = 0): List<RadioStation> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(tag.trim(), "UTF-8")
        val endpoint = "${getBaseUrl()}/json/stations/bytag/$encoded?limit=$limit&offset=$offset&order=clickcount&reverse=true"
        fetchAndParse(endpoint, tag)
    }

    suspend fun getTopClickStations(limit: Int = 300, offset: Int = 0): List<RadioStation> = withContext(Dispatchers.IO) {
        val endpoint = "${getBaseUrl()}/json/stations/topclick/$limit?offset=$offset"
        fetchAndParse(endpoint, "Top Click")
    }

    suspend fun getTopVotedStations(limit: Int = 250, offset: Int = 0): List<RadioStation> = withContext(Dispatchers.IO) {
        val endpoint = "${getBaseUrl()}/json/stations/topvote/$limit?offset=$offset"
        fetchAndParse(endpoint, "Top Voted")
    }

    private fun fetchAndParse(endpoint: String, contextTag: String): List<RadioStation> {
        val requestPath = try {
            URL(endpoint).file
        } catch (error: Exception) {
            Log.w(TAG, "Invalid RadioBrowser endpoint ($contextTag): ${error.message}")
            return emptyList()
        }

        val firstServerIndex = currentServerIndex
        var lastError: Exception? = null

        // Retry the same request on each public mirror before returning an empty result.
        for (attempt in SERVERS.indices) {
            val serverIndex = (firstServerIndex + attempt) % SERVERS.size
            var conn: HttpURLConnection? = null

            try {
                val url = URL(SERVERS[serverIndex] + requestPath)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", "CinemaX/2.0")
                    setRequestProperty("Accept", "application/json")
                }

                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    lastError = IllegalStateException(
                        "Mirror returned HTTP ${conn.responseCode}"
                    )
                    continue
                }

                val responseBody = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val jsonArray = JSONArray(responseBody)
                if (jsonArray.length() == 0) {
                    lastError = IllegalStateException("Mirror returned an empty page")
                    continue
                }
                val results = mutableListOf<RadioStation>()

                for (i in 0 until jsonArray.length()) {
                    val obj = jsonArray.optJSONObject(i) ?: continue
                    val streamUrl = obj.optString("url_resolved").takeIf { it.isNotBlank() }
                        ?: obj.optString("url")
                    if (streamUrl.isBlank() || (!streamUrl.startsWith("http://") && !streamUrl.startsWith("https://"))) {
                        continue
                    }

                    val name = obj.optString("name", "إذاعة عالمية").trim()
                    val country = obj.optString("country", "دولي").trim()
                    val tags = obj.optString("tags", "").trim()
                    val favicon = obj.optString("favicon", "").takeIf { it.isNotBlank() }
                    val bitrate = obj.optInt("bitrate", 64).let { if (it <= 0) 64 else it }
                    val uuid = obj.optString("stationuuid").takeIf { it.isNotBlank() }
                        ?: java.util.UUID.nameUUIDFromBytes(streamUrl.toByteArray(Charsets.UTF_8)).toString()

                    val category = when {
                        country.contains("France", ignoreCase = true) || tags.contains("french", ignoreCase = true) ->
                            RadioCategory.FRANCE_GLOBAL
                        country.contains("Turkey", ignoreCase = true) || tags.contains("turkish", ignoreCase = true) ->
                            RadioCategory.TURKISH_RADIO
                        country.contains("Egypt", ignoreCase = true) || country.contains("Saudi", ignoreCase = true) ||
                                country.contains("Kuwait", ignoreCase = true) || country.contains("Morocco", ignoreCase = true) ->
                            RadioCategory.ARABIC_RADIO
                        country.contains("United Kingdom", ignoreCase = true) || country.contains("United States", ignoreCase = true) ->
                            RadioCategory.UK_USA
                        tags.contains("quran", ignoreCase = true) || tags.contains("islam", ignoreCase = true) ->
                            RadioCategory.QURAN
                        tags.contains("classical", ignoreCase = true) || tags.contains("tarab", ignoreCase = true) ->
                            RadioCategory.TARAB
                        tags.contains("chill", ignoreCase = true) || tags.contains("ambient", ignoreCase = true) ->
                            RadioCategory.MUSIC_RELAX
                        else ->
                            RadioCategory.WORLD_GLOBAL
                    }

                    val desc = if (tags.isNotBlank()) {
                        "$country • $tags • $bitrate kbps"
                    } else {
                        "بث مباشر من $country بجودة $bitrate kbps"
                    }

                    results.add(
                        RadioStation(
                            id = uuid,
                            titleAr = name,
                            reciterOrDesc = desc,
                            streamUrl = streamUrl,
                            backupUrl = obj.optString("url"),
                            category = category,
                            bitrateKbps = bitrate,
                            isUltraLowData = bitrate <= 64,
                            iconName = "radio",
                            country = if (country.isNotBlank()) country else "العالم",
                            faviconUrl = favicon
                        )
                    )
                }

                // Prefer a mirror that returned usable station records. An empty or unusable
                // response is retried on the remaining mirrors before reporting no results.
                if (results.isEmpty()) {
                    lastError = IllegalStateException("Mirror returned no usable station records")
                    continue
                }
                currentServerIndex = serverIndex
                return results
            } catch (error: Exception) {
                lastError = error
                Log.w(
                    TAG,
                    "RadioBrowser mirror ${SERVERS[serverIndex]} failed ($contextTag): ${error.message}"
                )
            } finally {
                conn?.disconnect()
            }
        }

        Log.w(TAG, "All RadioBrowser mirrors failed ($contextTag): ${lastError?.message}")
        return emptyList()
    }
}
