package top.gapic.vpn.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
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
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object ServerRepository {
    private const val PREFS_NAME = "gapic_vpn_prefs"
    private const val KEY_CUSTOM_URL = "custom_servers_url"
    private const val KEY_INTERVAL_MIN = "refresh_interval_min"
    private const val KEY_SELECTED_COUNTRY = "selected_country_code"
    private const val KEY_PERSONAL_SERVERS = "personal_servers_json"
    private const val KEY_TURBO_BRIDGE = "turbo_bridge_enabled"
    private const val CACHE_FILENAME = "servers_cache.json"

    private val gson = Gson()
    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    private val _payload = MutableStateFlow<ServersPayload?>(null)
    val payload: StateFlow<ServersPayload?> = _payload.asStateFlow()

    private val _personalServers = MutableStateFlow<List<ServerItem>>(emptyList())
    val personalServers: StateFlow<List<ServerItem>> = _personalServers.asStateFlow()

    private val _turboBridgeEnabled = MutableStateFlow(true)
    val turboBridgeEnabled: StateFlow<Boolean> = _turboBridgeEnabled.asStateFlow()

    private val _localPings = MutableStateFlow<Map<String, Long>>(emptyMap())
    val localPings: StateFlow<Map<String, Long>> = _localPings.asStateFlow()

    private val _iranOpenIds = MutableStateFlow<Set<String>>(emptySet())
    val iranOpenIds: StateFlow<Set<String>> = _iranOpenIds.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _isPinging = MutableStateFlow(false)
    val isPinging: StateFlow<Boolean> = _isPinging.asStateFlow()

    private val _lastSyncError = MutableStateFlow<String?>(null)
    val lastSyncError: StateFlow<String?> = _lastSyncError.asStateFlow()

    private val _selectedCountry = MutableStateFlow("AUTO")
    val selectedCountry: StateFlow<String> = _selectedCountry.asStateFlow()

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _selectedCountry.value = prefs.getString(KEY_SELECTED_COUNTRY, "AUTO") ?: "AUTO"
        _turboBridgeEnabled.value = prefs.getBoolean(KEY_TURBO_BRIDGE, true)
        loadCacheFromDisk()
        loadPersonalServers()
    }

    fun setTurboBridgeEnabled(enabled: Boolean) {
        _turboBridgeEnabled.value = enabled
        prefs.edit().putBoolean(KEY_TURBO_BRIDGE, enabled).apply()
        _localPings.value = emptyMap()
    }

    fun isTurboBridgeActive(): Boolean {
        return _turboBridgeEnabled.value && _personalServers.value.isNotEmpty()
    }

    /**
     * Picks the best personal server to act as the Turbo Relay Bridge for [targetServer].
     * Enforces Xray's rule: never chain xtls-rprx-vision inside xtls-rprx-vision.
     */
    fun pickCompatibleBridge(targetServer: ServerItem): ServerItem? {
        if (!isTurboBridgeActive() || targetServer.isPersonal) return null
        val personal = _personalServers.value
        if (personal.isEmpty()) return null

        val targetHasVision = XrayConfigBuilder.hasVisionFlow(targetServer)
        val pings = _localPings.value
        val sortedPersonal = personal.sortedWith(
            compareBy<ServerItem> { srv ->
                val p = pings[srv.id]
                when {
                    p != null && p > 0L -> p
                    p != null && p < 0L -> 999999L
                    // Prefer fast TCP Reality over XHTTP/WS when compatible
                    srv.network == "tcp" -> 100L
                    srv.network == "xhttp" -> 200L
                    else -> 300L
                }
            }
        )

        if (!targetHasVision) {
            // Non-Vision target can ride on ANY bridge (including ultra-fast Finland-Main Vision!)
            return sortedPersonal.firstOrNull()
        }

        // Vision target MUST ride on a non-Vision bridge (e.g. XHTTP or WS/CDN)
        return sortedPersonal.firstOrNull { !XrayConfigBuilder.hasVisionFlow(it) }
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

    private fun savePersonalServers(list: List<ServerItem>) {
        _personalServers.value = list
        prefs.edit().putString(KEY_PERSONAL_SERVERS, gson.toJson(list)).apply()
    }

    /**
     * Imports either:
     *  - One or multiple direct URIs (vless://, trojan://, vmess://)
     *  - OR an http(s):// subscription link (e.g. 3X-UI Europe-VIP subscription, including self-signed HTTPS!)
     */
    suspend fun importPersonalInput(rawInput: String, label: String? = null): Result<Int> = withContext(Dispatchers.IO) {
        val text = rawInput.trim()
        if (text.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("لینک سرور یا سابسکریپشن را وارد کنید"))
        }

        val uriRegex = Regex("""(?i)(?:vless|trojan|vmess)://[^\s<>\"'`]+""")
        val foundUris = mutableListOf<String>()

        if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) {
            try {
                val body = fetchUserSubscription(text)
                foundUris.addAll(uriRegex.findAll(body).map { it.value })
                if (foundUris.isEmpty()) {
                    val cleaned = body.replace(Regex("""\s+"""), "")
                    val decoded = try {
                        String(Base64.decode(cleaned, Base64.DEFAULT or Base64.URL_SAFE), Charsets.UTF_8)
                    } catch (_: Exception) {
                        ""
                    }
                    foundUris.addAll(uriRegex.findAll(decoded).map { it.value })
                }
            } catch (e: Exception) {
                return@withContext Result.failure(
                    IllegalArgumentException("خطا در دریافت لینک سابسکریپشن: ${e.message ?: "خطای شبکه"}")
                )
            }
        } else {
            foundUris.addAll(uriRegex.findAll(text).map { it.value })
        }

        val parsedItems = foundUris.mapIndexedNotNull { idx, u ->
            val customName = if (!label.isNullOrBlank()) {
                if (foundUris.size == 1) label else "$label #${idx + 1}"
            } else {
                null
            }
            PersonalUriParser.parse(u, customName)
        }

        if (parsedItems.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException("هیچ کانفیگ معتبری (vless / trojan / vmess) در لینک پیدا نشد")
            )
        }

        val existingUris = _personalServers.value.map { it.uri }.toSet()
        val fresh = parsedItems.filterNot { it.uri in existingUris }
        val updated = fresh + _personalServers.value
        savePersonalServers(updated)
        Result.success(parsedItems.size)
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun fetchUserSubscription(url: String): String {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val sslCtx = SSLContext.getInstance("TLS").apply {
            init(null, trustAll, SecureRandom())
        }
        val client = OkHttpClient.Builder()
            .sslSocketFactory(sslCtx.socketFactory, trustAll[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "v2rayN/7.0")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    fun removePersonalServer(serverId: String) {
        val updated = _personalServers.value.filterNot { it.id == serverId }
        savePersonalServers(updated)
    }

    fun getCandidatesForSelection(selectionCode: String, excludeServerId: String? = null): List<ServerItem> {
        val all = _payload.value?.servers.orEmpty()
        val pings = _localPings.value
        val openSet = _iranOpenIds.value
        val turbo = isTurboBridgeActive()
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
                val bridgeBonus = if (turbo && !srv.isPersonal) {
                    val b = pickCompatibleBridge(srv)
                    when {
                        b != null && b.network == "tcp" -> 1200.0  // Can ride on ultra-fast Finland-Main!
                        b != null -> 600.0                         // Can ride on XHTTP/CDN bridge
                        else -> -8000.0                            // Incompatible Vision-in-Vision
                    }
                } else {
                    0.0
                }
                val localReachBonus = when {
                    p != null && p > 0 -> 2000.0 - (p.coerceAtMost(2000L) / 3.0)
                    !turbo && srv.id in openSet -> 900.0
                    p != null && p < 0 -> -5000.0
                    else -> 0.0
                }
                val backendScore = srv.qualityScore.toDouble() * 3.0 + srv.speedMbps.coerceAtMost(100.0) * 1.5
                bridgeBonus + localReachBonus + backendScore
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
                // jsDelivr CDN (27ms in Iran!) + GitHub Raw
                deriveFallbackUrls(primary).forEach { fb ->
                    if (fb !in this) add(fb)
                }
                if (primary !in this) add(primary)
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
                            .header("User-Agent", "GapicVPN-Android/2.0")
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
                }
            }
        }
        return list.distinct()
    }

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
        Log.i("GapicVPN", "Iran TCP scan: ${reachable.size}/${servers.size} reachable")
        reachable
    }

    suspend fun measureRealPing(
        server: ServerItem,
        timeoutMs: Long = 6500L,
        useBridgeIfEnabled: Boolean = true
    ): Long = withContext(Dispatchers.IO) {
        try {
            XrayCoreEnv.ensureInit(appContext)
            val bridge = if (useBridgeIfEnabled && !server.isPersonal) pickCompatibleBridge(server) else null
            val resolvedIps = XrayConfigBuilder.resolveHostIps(server.host)
            val bridgeIps = bridge?.let { XrayConfigBuilder.resolveHostIps(it.host) }.orEmpty()
            val probeJson = XrayConfigBuilder.buildDelayProbeConfig(server, resolvedIps, bridge, bridgeIps)
            val ms = withTimeoutOrNull(timeoutMs) {
                Libv2ray.measureOutboundDelay(probeJson, "http://www.gstatic.com/generate_204")
            } ?: -1L
            val result = if (ms > 0) ms else -1L
            val modeTag = if (bridge != null) "BRIDGE(${bridge.name})" else "DIRECT"
            if (result > 0) {
                Log.i("GapicVPN", "RealPing OK [$modeTag]: ${server.countryCode} ${server.name} = ${result}ms")
                _iranOpenIds.update { it + server.id }
            } else {
                Log.w("GapicVPN", "RealPing FAIL [$modeTag]: ${server.countryCode} ${server.name}")
            }
            _localPings.update { it + (server.id to result) }
            result
        } catch (e: Exception) {
            Log.w("GapicVPN", "RealPing ERR [${server.countryCode} ${server.host}]: ${e.message}")
            _localPings.update { it + (server.id to -1L) }
            -1L
        }
    }

    suspend fun pingAllRepresentativeServers() = withContext(Dispatchers.IO) {
        if (!_isPinging.compareAndSet(false, true)) return@withContext
        try {
            val personal = _personalServers.value
            val publicServers = _payload.value?.servers.orEmpty()
            if (personal.isEmpty() && publicServers.isEmpty()) return@withContext

            val sem = Semaphore(4)
            // Always real-ping personal servers directly first so we know the fastest Turbo Bridge!
            if (personal.isNotEmpty()) {
                coroutineScope {
                    personal.map { srv ->
                        async {
                            sem.withPermit { measureRealPing(srv, 5500L, useBridgeIfEnabled = false) }
                        }
                    }.awaitAll()
                }
            }

            val toRealPing = if (isTurboBridgeActive()) {
                // Turbo Bridge bypasses Iran IP blocks! Pick top bridge-compatible servers per country
                val byCountry = publicServers.groupBy { it.countryCode }
                buildList {
                    byCountry.values.forEach { list ->
                        val compat = list.filter { pickCompatibleBridge(it) != null }
                            .sortedByDescending {
                                val b = pickCompatibleBridge(it)
                                (if (b?.network == "tcp") 1000 else 0) + it.qualityScore
                            }
                        addAll(compat.take(3))
                    }
                }
            } else {
                // Direct Free Mode: Stage-1 fast TCP scan across all 100 servers on Iran ISP
                val tcpOpen = scanTcpReachableServers(publicServers)
                val byCountry = tcpOpen.groupBy { it.first.countryCode }
                buildList {
                    byCountry.values.forEach { list ->
                        addAll(list.take(3).map { it.first })
                    }
                }
            }

            coroutineScope {
                toRealPing.distinctBy { it.id }.map { srv ->
                    async {
                        sem.withPermit {
                            measureRealPing(srv, 6500L, useBridgeIfEnabled = true)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            _isPinging.value = false
        }
    }

    suspend fun findFastestWorkingServer(
        candidates: List<ServerItem>,
        maxCandidates: Int = 12
    ): Pair<ServerItem, Long>? = withContext(Dispatchers.IO) {
        if (candidates.isEmpty()) return@withContext null

        val probePool = if (isTurboBridgeActive() && candidates.none { it.isPersonal }) {
            // In Turbo Bridge mode, filter to bridge-compatible servers (fast TCP bridge first!)
            candidates.filter { pickCompatibleBridge(it) != null }.take(maxCandidates)
        } else {
            // Direct mode: fast Iran TCP scan first
            val tcpOpen = scanTcpReachableServers(candidates)
            if (tcpOpen.isNotEmpty()) {
                tcpOpen.take(maxCandidates).map { it.first }
            } else {
                candidates.take(maxCandidates)
            }
        }

        val sem = Semaphore(4)
        val results = coroutineScope {
            probePool.map { srv ->
                async {
                    sem.withPermit {
                        val ms = measureRealPing(srv, 6000L, useBridgeIfEnabled = true)
                        srv to ms
                    }
                }
            }.awaitAll()
        }

        results
            .filter { it.second > 0L }
            .maxByOrNull { (srv, pingMs) ->
                val pingScore = (2000.0 - pingMs.coerceAtMost(2000L)) / 18.0
                val bwScore = srv.speedMbps.coerceAtMost(80.0) * 1.4
                val qScore = srv.qualityScore.toDouble()
                val fastBridgeBonus = if (isTurboBridgeActive() && pickCompatibleBridge(srv)?.network == "tcp") 150.0 else 0.0
                pingScore + bwScore + qScore + fastBridgeBonus
            }
    }
}
