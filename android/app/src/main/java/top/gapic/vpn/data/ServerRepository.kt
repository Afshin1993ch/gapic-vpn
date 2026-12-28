package top.gapic.vpn.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.Libv2ray
import okhttp3.OkHttpClient
import okhttp3.Request
import top.gapic.vpn.BuildConfig
import top.gapic.vpn.model.PersonalUriParser
import top.gapic.vpn.model.ServerItem
import top.gapic.vpn.model.ServersPayload
import top.gapic.vpn.vpn.ConnectionStatus
import top.gapic.vpn.vpn.VpnStateHolder
import top.gapic.vpn.vpn.XrayConfigBuilder
import top.gapic.vpn.vpn.XrayCoreEnv
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit

object ServerRepository {
    private const val PREFS_NAME = "gapic_vpn_prefs"
    private const val KEY_CUSTOM_URL = "custom_servers_url"
    private const val KEY_INTERVAL_MIN = "refresh_interval_min"
    private const val KEY_SELECTED_COUNTRY = "selected_country_code"
    private const val KEY_PERSONAL_SERVERS = "personal_servers_json"
    private const val CACHE_FILENAME = "servers_cache.json"

    private val gson = Gson()
    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    private val _payload = MutableStateFlow<ServersPayload?>(null)
    val payload: StateFlow<ServersPayload?> = _payload.asStateFlow()

    private val _personalServers = MutableStateFlow<List<ServerItem>>(emptyList())
    val personalServers: StateFlow<List<ServerItem>> = _personalServers.asStateFlow()

    private val _localPings = MutableStateFlow<Map<String, Long>>(emptyMap())
    val localPings: StateFlow<Map<String, Long>> = _localPings.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _isPinging = MutableStateFlow(false)
    val isPinging: StateFlow<Boolean> = _isPinging.asStateFlow()

    private val _iranOpenIds = MutableStateFlow<Set<String>>(emptySet())
    val iranOpenIds: StateFlow<Set<String>> = _iranOpenIds.asStateFlow()

    private val _lastSyncError = MutableStateFlow<String?>(null)
    val lastSyncError: StateFlow<String?> = _lastSyncError.asStateFlow()

    private val _selectedCountry = MutableStateFlow("AUTO")
    val selectedCountry: StateFlow<String> = _selectedCountry.asStateFlow()

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _selectedCountry.value = prefs.getString(KEY_SELECTED_COUNTRY, "AUTO") ?: "AUTO"
        loadCacheFromDisk()
        loadPersonalServers()
    }

    fun getServersUrl(): String {
        val custom = prefs.getString(KEY_CUSTOM_URL, null)?.trim()
        return if (!custom.isNullOrBlank()) custom else BuildConfig.DEFAULT_SERVERS_URL
    }

    fun setCustomServersUrl(url: String) {
        prefs.edit().putString(KEY_CUSTOM_URL, url.trim()).apply()
    }

    fun getRefreshIntervalMinutes(): Long {
        return prefs.getLong(KEY_INTERVAL_MIN, 5L).coerceIn(5L, 60L)
    }

    fun setRefreshIntervalMinutes(minutes: Long) {
        val safe = minutes.coerceIn(5L, 60L)
        prefs.edit().putLong(KEY_INTERVAL_MIN, safe).apply()
        ServerSyncWorker.schedule(appContext, safe.coerceAtLeast(15L))
    }

    fun setSelectedCountry(code: String) {
        _selectedCountry.value = code
        prefs.edit().putString(KEY_SELECTED_COUNTRY, code).apply()
    }

    fun clearSyncError() {
        _lastSyncError.value = null
    }

    private fun isNetworkAvailable(): Boolean {
        return try {
            val cm = appContext.getSystemService(android.net.ConnectivityManager::class.java)
            val net = cm?.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun loadCacheFromDisk() {
        try {
            val file = File(appContext.filesDir, CACHE_FILENAME)
            if (file.exists()) {
                val parsed = gson.fromJson(file.readText(Charsets.UTF_8), ServersPayload::class.java)
                if (parsed != null && parsed.servers.isNotEmpty()) {
                    _payload.value = parsed
                    return
                }
            }
        } catch (_: Exception) {
        }
        // Fallback to bundled seed servers so app works on first launch even offline or behind ISP blocks
        try {
            appContext.assets.open("servers_seed.json").bufferedReader(Charsets.UTF_8).use { reader ->
                val raw = reader.readText()
                val parsed = gson.fromJson(raw, ServersPayload::class.java)
                if (parsed != null && parsed.servers.isNotEmpty()) {
                    _payload.value = parsed
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun loadPersonalServers() {
        try {
            val raw = prefs.getString(KEY_PERSONAL_SERVERS, null) ?: return
            val type = object : TypeToken<List<ServerItem>>() {}.type
            val list: List<ServerItem> = gson.fromJson(raw, type) ?: emptyList()
            _personalServers.value = list
        } catch (_: Exception) {
            _personalServers.value = emptyList()
        }
    }

    fun addPersonalServer(uri: String, label: String? = null): Result<ServerItem> {
        val parsed = PersonalUriParser.parse(uri, label)
            ?: return Result.failure(IllegalArgumentException("فرمت لینک معتبر نیست (فقط vless:// ، trojan:// یا vmess://)"))
        val updated = listOf(parsed) + _personalServers.value
        _personalServers.value = updated
        prefs.edit().putString(KEY_PERSONAL_SERVERS, gson.toJson(updated)).apply()
        return Result.success(parsed)
    }

    fun removePersonalServer(serverId: String) {
        val updated = _personalServers.value.filterNot { it.id == serverId }
        _personalServers.value = updated
        prefs.edit().putString(KEY_PERSONAL_SERVERS, gson.toJson(updated)).apply()
    }

    fun getCandidatesForSelection(selectionCode: String, excludeServerId: String? = null): List<ServerItem> {
        val all = _payload.value?.servers.orEmpty()
        val pings = _localPings.value
        val openSet = _iranOpenIds.value
        val base = when (selectionCode) {
            "AUTO" -> all
            "CUSTOM" -> _personalServers.value
            else -> all.filter { it.countryCode.equals(selectionCode, ignoreCase = true) }
        }.let { list ->
            if (excludeServerId != null && list.size > 1) list.filterNot { it.id == excludeServerId } else list
        }
        return base.sortedWith(
            compareByDescending<ServerItem> { srv ->
                val p = pings[srv.id]
                val localReachBonus = when {
                    p != null && p > 0 -> 2000.0 - (p.coerceAtMost(2000L) / 3.0)
                    srv.id in openSet -> 900.0
                    p != null && p < 0 -> -5000.0
                    else -> 0.0
                }
                val backendScore = srv.qualityScore.toDouble() * 3.0 + srv.speedMbps.coerceAtMost(100.0) * 1.5
                localReachBonus + backendScore
            }
        )
    }

    suspend fun refreshServers(): Boolean = withContext(Dispatchers.IO) {
        if (!_isRefreshing.compareAndSet(false, true)) return@withContext false
        _lastSyncError.value = null
        try {
            if (!isNetworkAvailable()) {
                _lastSyncError.value = "اینترنت گوشی (وای‌فای یا دیتای موبایل) خاموش است."
                return@withContext false
            }

            val primary = getServersUrl()
            val urls = buildList {
                add(primary)
                deriveFallbackUrls(primary).forEach { fb ->
                    if (fb !in this) add(fb)
                }
            }

            val clients = buildList {
                if (VpnStateHolder.state.value.status == ConnectionStatus.CONNECTED) {
                    add(
                        OkHttpClient.Builder()
                            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", XrayConfigBuilder.LOCAL_SOCKS_PORT)))
                            .connectTimeout(10, TimeUnit.SECONDS)
                            .readTimeout(12, TimeUnit.SECONDS)
                            .build()
                    )
                }
                add(
                    OkHttpClient.Builder()
                        .connectTimeout(10, TimeUnit.SECONDS)
                        .readTimeout(12, TimeUnit.SECONDS)
                        .build()
                )
            }

            var lastErr = "ارتباط با سرور لیست برقرار نشد. اینترنت را چک کنید."
            for (client in clients) {
                for (url in urls) {
                    try {
                        val req = Request.Builder()
                            .url(url)
                            .header("Cache-Control", "no-cache")
                            .header("User-Agent", "GapicVPN-Android/1.0")
                            .build()
                        client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                lastErr = "خطا در دریافت لیست (کد ${resp.code})"
                                return@use
                            }
                            val body = resp.body?.string().orEmpty()
                            val parsed = gson.fromJson(body, ServersPayload::class.java)
                            if (parsed != null && parsed.servers.isNotEmpty()) {
                                _payload.value = parsed
                                File(appContext.filesDir, CACHE_FILENAME).writeText(body, Charsets.UTF_8)
                                _lastSyncError.value = null
                                return@withContext true
                            } else {
                                lastErr = "لیست سرورها خالی بود"
                            }
                        }
                    } catch (e: Exception) {
                        val msg = e.message.orEmpty()
                        lastErr = when {
                            msg.contains("Unable to resolve host", ignoreCase = true) ->
                                "دسترسی به اینترنت یا DNS برقرار نیست. وای‌فای/دیتا را بررسی کنید."
                            msg.contains("timeout", ignoreCase = true) ->
                                "پاسخ از سرور لیست طول کشید. دوباره تلاش کنید."
                            else -> "خطا در دریافت لیست سرورها (اینترنت را چک کنید)."
                        }
                    }
                }
            }
            _lastSyncError.value = lastErr
            false
        } finally {
            _isRefreshing.value = false
        }
    }

    private fun deriveFallbackUrls(primary: String): List<String> {
        val list = mutableListOf<String>()
        if (primary == BuildConfig.DEFAULT_SERVERS_URL && BuildConfig.FALLBACK_SERVERS_URL.isNotBlank()) {
            list.add(BuildConfig.FALLBACK_SERVERS_URL)
        }
        val prefix = "https://raw.githubusercontent.com/"
        if (primary.startsWith(prefix)) {
            val parts = primary.removePrefix(prefix).split("/")
            if (parts.size >= 4) {
                val user = parts[0]
                val repo = parts[1]
                val branch = parts[2]
                val path = parts.drop(3).joinToString("/")
                list.add("https://cdn.jsdelivr.net/gh/$user/$repo@$branch/$path")
                list.add("https://fastly.jsdelivr.net/gh/$user/$repo@$branch/$path")
                list.add("https://gcore.jsdelivr.net/gh/$user/$repo@$branch/$path")
                if (branch != "main") {
                    list.add("https://raw.githubusercontent.com/$user/$repo/main/$path")
                    list.add("https://cdn.jsdelivr.net/gh/$user/$repo@main/$path")
                }
            }
        }
        return list.distinct()
    }

    /**
     * Ultra-fast direct TCP handshake test from the user's real Iranian network (~1.5s across 100 servers).
     */
    private fun tcpProbeOnce(host: String, port: Int, timeoutMs: Int = 1500): Long {
        val start = System.currentTimeMillis()
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            (System.currentTimeMillis() - start).coerceAtLeast(1L)
        } catch (_: Exception) {
            -1L
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Stage-1 parallel TCP scan across ALL servers to filter out Iran-IP-blocked nodes in ~1.5 seconds.
     */
    suspend fun scanTcpReachableServers(servers: List<ServerItem>): List<Pair<ServerItem, Long>> = withContext(Dispatchers.IO) {
        if (servers.isEmpty()) return@withContext emptyList()
        val sem = Semaphore(28)
        val results = coroutineScope {
            servers.map { srv ->
                async {
                    sem.withPermit {
                        val ms = tcpProbeOnce(srv.host, srv.port, 1600)
                        srv to ms
                    }
                }
            }.awaitAll()
        }
        val reachable = results.filter { it.second > 0L }.sortedWith(
            compareBy<Pair<ServerItem, Long>> { it.second }
                .thenByDescending { it.first.qualityScore }
        )
        val failedIds = results.filter { it.second < 0L }.map { it.first.id }
        val openIds = reachable.map { it.first.id }.toSet()
        _iranOpenIds.update { it + openIds - failedIds.toSet() }
        if (failedIds.isNotEmpty()) {
            _localPings.update { cur ->
                val m = cur.toMutableMap()
                failedIds.forEach { id -> if (m[id] == null) m[id] = -1L }
                m
            }
        }
        Log.i("GapicVPN", "Iran TCP scan: ${reachable.size}/${servers.size} servers reachable from this ISP")
        reachable
    }

    suspend fun measureRealPing(server: ServerItem, timeoutMs: Long = 6500L): Long = withContext(Dispatchers.IO) {
        try {
            XrayCoreEnv.ensureInit(appContext)
            val resolvedIps = XrayConfigBuilder.resolveHostIps(server.host)
            val probeJson = XrayConfigBuilder.buildDelayProbeConfig(server, resolvedIps)
            // Plain HTTP generate_204 inside the encrypted VLESS/Reality tunnel avoids Android CA issues and saves 1 RTT
            val ms = withTimeoutOrNull(timeoutMs) {
                Libv2ray.measureOutboundDelay(probeJson, "http://www.gstatic.com/generate_204")
            } ?: -1L
            val result = if (ms > 0) ms else -1L
            if (result > 0) {
                Log.i("GapicVPN", "RealPing OK: ${server.countryCode} ${server.name} (${server.host}:${server.port}) = ${result}ms")
                _iranOpenIds.update { it + server.id }
            } else {
                Log.w("GapicVPN", "RealPing TIMEOUT/FAIL: ${server.countryCode} ${server.name} (${server.host}:${server.port})")
            }
            _localPings.update { it + (server.id to result) }
            result
        } catch (e: Exception) {
            Log.w("GapicVPN", "RealPing ERR [${server.countryCode} ${server.host}:${server.port}]: ${e.message}")
            _localPings.update { it + (server.id to -1L) }
            -1L
        }
    }

    /**
     * 2-Stage Smart Iran Scan:
     *   Stage 1: Parallel TCP scan across ALL servers (~1.5s) to drop IP-blocked nodes immediately.
     *   Stage 2: Real Xray HTTP-204 test on the top Iran-TCP-open servers of EVERY reachable country!
     */
    suspend fun pingAllRepresentativeServers() = withContext(Dispatchers.IO) {
        if (!_isPinging.compareAndSet(false, true)) return@withContext
        try {
            val allServers = _personalServers.value + _payload.value?.servers.orEmpty()
            if (allServers.isEmpty()) return@withContext

            val tcpOpen = scanTcpReachableServers(allServers)
            val byCountry = tcpOpen.groupBy { it.first.countryCode }
            val toRealPing = mutableListOf<ServerItem>()
            toRealPing.addAll(_personalServers.value)
            byCountry.values.forEach { list ->
                toRealPing.addAll(list.take(3).map { it.first })
            }

            val sem = Semaphore(4)
            coroutineScope {
                toRealPing.distinctBy { it.id }.map { srv ->
                    async {
                        sem.withPermit {
                            measureRealPing(srv, 6500L)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            _isPinging.value = false
        }
    }

    /**
     * 2-Stage Smart Connect Selector:
     *   Stage 1: Scans ALL candidates in the selected country (or ALL 100 servers for AUTO) via fast TCP (~1.5s).
     *   Stage 2: Real Xray delay test on top 10 Iran-TCP-open servers, returning the fastest verified working node!
     */
    suspend fun findFastestWorkingServer(
        candidates: List<ServerItem>,
        maxCandidates: Int = 10
    ): Pair<ServerItem, Long>? = withContext(Dispatchers.IO) {
        if (candidates.isEmpty()) return@withContext null

        // Stage 1: Filter ALL candidates by real Iran TCP reachability first (~1.5s!)
        val tcpOpen = scanTcpReachableServers(candidates)
        val probePool = if (tcpOpen.isNotEmpty()) {
            tcpOpen.take(maxCandidates).map { it.first }
        } else {
            candidates.take(maxCandidates)
        }

        // Stage 2: Real Xray end-to-end 204 test ONLY on Iran-reachable servers
        val sem = Semaphore(4)
        val results = coroutineScope {
            probePool.map { srv ->
                async {
                    sem.withPermit {
                        val ms = measureRealPing(srv, 6000L)
                        srv to ms
                    }
                }
            }.awaitAll()
        }

        // Pick best server balancing low real Iran ping + high backend speed/quality
        results
            .filter { it.second > 0L }
            .maxByOrNull { (srv, pingMs) ->
                val pingScore = (2000.0 - pingMs.coerceAtMost(2000L)) / 18.0
                val bwScore = srv.speedMbps.coerceAtMost(80.0) * 1.4
                val qScore = srv.qualityScore.toDouble()
                pingScore + bwScore + qScore
            }
            ?: tcpOpen.firstOrNull()?.let { it.first to it.second }
    }
}
