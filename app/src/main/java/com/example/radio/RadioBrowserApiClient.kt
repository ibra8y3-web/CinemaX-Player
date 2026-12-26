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
    
    // Use the official round-robin entry point, then discover currently active mirrors.
    private const val SERVER_DISCOVERY_URL = "https://all.api.radio-browser.info/json/servers"
    private val FALLBACK_SERVERS = listOf(
        "https://all.api.radio-browser.info",
        "https://de1.api.radio-browser.info",
        "https://nl1.api.radio-browser.info",
        "https://at1.api.radio-browser.info"
    )

    @Volatile private var activeServers: List<String> = FALLBACK_SERVERS
    @Volatile private var currentServerIndex = 0
    @Volatile private var lastServerDiscoveryMs = 0L

    private fun refreshActiveServersIfNeeded() {
        val now = System.currentTimeMillis()
        if (now - lastServerDiscoveryMs < 10 * 60 * 1000L) return

        synchronized(this) {
            val checkedAt = System.currentTimeMillis()
            if (checkedAt - lastServerDiscoveryMs < 10 * 60 * 1000L) return
            // Set the timestamp before the request so parallel callers do not stampede discovery.
            lastServerDiscoveryMs = checkedAt
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(SERVER_DISCOVERY_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2500
                    readTimeout = 2500
                    setRequestProperty("User-Agent", "CinemaX/2.0")
                    setRequestProperty("Accept", "application/json")
                }
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return

                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONArray(body)
                val discovered = buildList {
                    for (index in 0 until json.length()) {
                        val name = json.optJSONObject(index)?.optString("name")?.trim().orEmpty()
                        if (name.endsWith(".api.radio-browser.info", ignoreCase = true) &&
                            name.matches(Regex("[A-Za-z0-9.-]+"))
                        ) {
                            add("https://$name")
                        }
                    }
                }.distinct()

                if (discovered.isNotEmpty()) {
                    activeServers = (discovered + "https://all.api.radio-browser.info").distinct()
                    currentServerIndex = 0
                    Log.i(TAG, "Discovered ${discovered.size} active Radio-Browser mirrors")
                }
            } catch (error: Exception) {
                Log.w(TAG, "Could not refresh Radio-Browser mirror list; using cached mirrors: ${error.message}")
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun getAvailableServers(): List<String> {
        refreshActiveServersIfNeeded()
        return activeServers
    }

    private fun getBaseUrl(): String {
        val servers = getAvailableServers()
        return servers[currentServerIndex.mod(servers.size)]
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

        val servers = getAvailableServers()
        val firstServerIndex = currentServerIndex.mod(servers.size)
        var lastError: Exception? = null

        // Retry the same request on every discovered live mirror before returning an empty result.
        for (attempt in servers.indices) {
            val serverIndex = (firstServerIndex + attempt) % servers.size
            var conn: HttpURLConnection? = null

            try {
                val url = URL(servers[serverIndex] + requestPath)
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
                    "RadioBrowser mirror ${servers[serverIndex]} failed ($contextTag): ${error.message}"
                )
            } finally {
                conn?.disconnect()
            }
        }

        Log.w(TAG, "All RadioBrowser mirrors failed ($contextTag): ${lastError?.message}")
        return emptyList()
    }
}
