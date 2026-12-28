package top.gapic.vpn.model

import android.net.Uri
import android.util.Base64
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import java.net.URLDecoder
import java.util.UUID

data class ServersPayload(
    @SerializedName("version") val version: Int = 1,
    @SerializedName("updated_utc") val updatedUtc: String = "",
    @SerializedName("updated_epoch") val updatedEpoch: Long = 0L,
    @SerializedName("verified_with_xray") val verifiedWithXray: Boolean = true,
    @SerializedName("total_servers") val totalServers: Int = 0,
    @SerializedName("countries") val countries: List<CountrySummary> = emptyList(),
    @SerializedName("servers") val servers: List<ServerItem> = emptyList()
)

data class CountrySummary(
    @SerializedName("code") val code: String = "XX",
    @SerializedName("name_fa") val nameFa: String = "سایر",
    @SerializedName("name_en") val nameEn: String = "Other",
    @SerializedName("flag") val flag: String = "🌐",
    @SerializedName("count") val count: Int = 0,
    @SerializedName("best_delay_ms") val bestDelayMs: Int = 0,
    @SerializedName("best_speed_mbps") val bestSpeedMbps: Double = 0.0,
    @SerializedName("best_quality") val bestQuality: Int = 0
)

data class ServerItem(
    @SerializedName("id") val id: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("country_code") val countryCode: String = "XX",
    @SerializedName("country_name_fa") val countryNameFa: String = "سایر",
    @SerializedName("country_name_en") val countryNameEn: String = "Other",
    @SerializedName("flag") val flag: String = "🌐",
    @SerializedName("delay_ms") val delayMs: Int = 0,
    @SerializedName("speed_mbps") val speedMbps: Double = 0.0,
    @SerializedName("quality_score") val qualityScore: Int = 0,
    @SerializedName("clean_ip") val cleanIp: Boolean = true,
    @SerializedName("is_residential") val isResidential: Boolean = false,
    @SerializedName("city") val city: String = "",
    @SerializedName("isp") val isp: String = "",
    @SerializedName("protocol") val protocol: String = "vless",
    @SerializedName("network") val network: String = "tcp",
    @SerializedName("security") val security: String = "reality",
    @SerializedName("proto_label") val protoLabel: String = "VLESS",
    @SerializedName("host") val host: String = "",
    @SerializedName("port") val port: Int = 443,
    @SerializedName("exit_ip") val exitIp: String = "",
    @SerializedName("uri") val uri: String = "",
    @SerializedName("xray_outbound") val xrayOutbound: JsonObject? = null,
    @SerializedName("is_personal") val isPersonal: Boolean = false
)

data class PersonalSubInfo(
    @SerializedName("url") val url: String = "",
    @SerializedName("title") val title: String = "اشتراک اختصاصی",
    @SerializedName("upload_bytes") val uploadBytes: Long = 0L,
    @SerializedName("download_bytes") val downloadBytes: Long = 0L,
    @SerializedName("total_bytes") val totalBytes: Long = 0L,
    @SerializedName("expire_epoch") val expireEpoch: Long = 0L,
    @SerializedName("updated_epoch") val updatedEpoch: Long = 0L
) {
    val usedBytes: Long get() = (uploadBytes + downloadBytes).coerceAtLeast(0L)
    val remainingBytes: Long get() = if (totalBytes > 0L) (totalBytes - usedBytes).coerceAtLeast(0L) else 0L
    val progressFraction: Float get() = if (totalBytes > 0L) (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class ProVpnSettings(
    val blockQuic: Boolean = true,
    val bypassIranDomains: Boolean = true,
    val bypassIranApps: Boolean = true,
    val adBlockEnabled: Boolean = true,
    val autoCallRecovery: Boolean = true,
    val tlsFragmentForCdn: Boolean = false,
    val dnsPreset: String = "CLOUDFLARE", // CLOUDFLARE | GOOGLE | ADGUARD | QUAD9
    val customBypassPackages: Set<String> = emptySet()
)

data class LiveTunnelCheckResult(
    val countryCode: String,
    val city: String,
    val exitIp: String,
    val isp: String,
    val speedMbps: Double,
    val pingMs: Long
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isIranianPreset: Boolean
)

sealed class SelectionTarget {
    data object AutoFastest : SelectionTarget()
    data class Country(val code: String, val nameFa: String, val flag: String) : SelectionTarget()
    data class SpecificServer(val server: ServerItem) : SelectionTarget()
}

object PersonalUriParser {
    private val validFlows = setOf("", "xtls-rprx-vision", "xtls-rprx-vision-udp443")

    fun parse(rawInput: String, customLabel: String? = null): ServerItem? {
        val text = rawInput.trim()
        return when {
            text.startsWith("vless://", ignoreCase = true) -> parseVless(text, customLabel)
            text.startsWith("trojan://", ignoreCase = true) -> parseTrojan(text, customLabel)
            text.startsWith("vmess://", ignoreCase = true) -> parseVmess(text, customLabel)
            else -> null
        }
    }

    private fun parseVless(raw: String, customLabel: String?): ServerItem? {
        return try {
            val uri = Uri.parse(raw)
            val uid = uri.userInfo?.trim().orEmpty()
            val host = uri.host?.trim().orEmpty()
            val port = uri.port
            if (uid.isBlank() || host.isBlank() || port <= 0) return null

            val params = queryMap(uri)
            val rawNet = (params["type"] ?: "tcp").lowercase()
            val net = when (rawNet) {
                "raw" -> "tcp"
                "splithttp" -> "xhttp"
                else -> rawNet
            }
            val sec = (params["security"] ?: "none").lowercase()
            val stream = buildStreamSettings(net, sec, host, params) ?: return null

            val settings = JsonObject().apply {
                addProperty("address", host)
                addProperty("port", port)
                addProperty("id", uid)
                addProperty("encryption", params["encryption"]?.ifBlank { "none" } ?: "none")
                val flow = params["flow"]?.trim().orEmpty()
                if (flow.isNotEmpty() && flow in validFlows && net == "tcp" && (sec == "reality" || sec == "tls")) {
                    addProperty("flow", flow)
                }
            }

            val outbound = JsonObject().apply {
                addProperty("tag", "proxy")
                addProperty("protocol", "vless")
                add("settings", settings)
                add("streamSettings", stream)
            }

            val remark = customLabel?.takeIf { it.isNotBlank() }
                ?: decodeUrl(uri.fragment.orEmpty()).ifBlank { "سرور شخصی ($host)" }

            ServerItem(
                id = "personal-${UUID.randomUUID().toString().take(8)}",
                name = remark,
                countryCode = "CUSTOM",
                countryNameFa = "شخصی",
                countryNameEn = "Personal",
                flag = "⭐",
                delayMs = 0,
                protocol = "vless",
                network = net,
                security = sec,
                protoLabel = "VLESS · ${sec.uppercase()}",
                host = host,
                port = port,
                exitIp = host,
                uri = raw,
                xrayOutbound = outbound,
                isPersonal = true
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseTrojan(raw: String, customLabel: String?): ServerItem? {
        return try {
            val uri = Uri.parse(raw)
            val password = uri.userInfo?.trim().orEmpty()
            val host = uri.host?.trim().orEmpty()
            val port = uri.port
            if (password.isBlank() || host.isBlank() || port <= 0) return null

            val params = queryMap(uri)
            val rawNet = (params["type"] ?: "tcp").lowercase()
            val net = if (rawNet == "raw") "tcp" else rawNet
            val sec = (params["security"] ?: "tls").lowercase()
            val stream = buildStreamSettings(net, sec, host, params) ?: return null

            val settings = JsonObject().apply {
                addProperty("address", host)
                addProperty("port", port)
                addProperty("password", password)
            }

            val outbound = JsonObject().apply {
                addProperty("tag", "proxy")
                addProperty("protocol", "trojan")
                add("settings", settings)
                add("streamSettings", stream)
            }

            val remark = customLabel?.takeIf { it.isNotBlank() }
                ?: decodeUrl(uri.fragment.orEmpty()).ifBlank { "سرور شخصی ($host)" }

            ServerItem(
                id = "personal-${UUID.randomUUID().toString().take(8)}",
                name = remark,
                countryCode = "CUSTOM",
                countryNameFa = "شخصی",
                countryNameEn = "Personal",
                flag = "⭐",
                delayMs = 0,
                protocol = "trojan",
                network = net,
                security = sec,
                protoLabel = "TROJAN · ${sec.uppercase()}",
                host = host,
                port = port,
                exitIp = host,
                uri = raw,
                xrayOutbound = outbound,
                isPersonal = true
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseVmess(raw: String, customLabel: String?): ServerItem? {
        return try {
            val cleaned = raw.removePrefix("vmess://").trim().replace(Regex("""\s+"""), "").replace('-', '+').replace('_', '/')
            val padded = cleaned + "=".repeat((4 - (cleaned.length % 4)) % 4)
            val decoded = String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
            val obj = JsonParser.parseString(decoded).asJsonObject
            val host = obj.get("add")?.asString?.trim().orEmpty()
            val port = obj.get("port")?.asInt ?: 0
            val uid = obj.get("id")?.asString?.trim().orEmpty()
            if (host.isBlank() || port <= 0 || uid.isBlank()) return null

            val net = obj.get("net")?.asString?.lowercase()?.ifBlank { "tcp" } ?: "tcp"
            val sec = if (obj.get("tls")?.asString?.equals("tls", ignoreCase = true) == true) "tls" else "none"
            val params = mapOf(
                "sni" to (obj.get("sni")?.asString?.ifBlank { null } ?: obj.get("host")?.asString ?: host),
                "host" to (obj.get("host")?.asString ?: ""),
                "path" to (obj.get("path")?.asString ?: "/"),
                "fp" to (obj.get("fp")?.asString ?: "chrome")
            )
            val stream = buildStreamSettings(net, sec, host, params) ?: return null

            val settings = JsonObject().apply {
                addProperty("address", host)
                addProperty("port", port)
                addProperty("id", uid)
                addProperty("security", "auto")
            }

            val outbound = JsonObject().apply {
                addProperty("tag", "proxy")
                addProperty("protocol", "vmess")
                add("settings", settings)
                add("streamSettings", stream)
            }

            val remark = customLabel?.takeIf { it.isNotBlank() }
                ?: obj.get("ps")?.asString?.takeIf { it.isNotBlank() }
                ?: "سرور شخصی ($host)"

            ServerItem(
                id = "personal-${UUID.randomUUID().toString().take(8)}",
                name = remark,
                countryCode = "CUSTOM",
                countryNameFa = "شخصی",
                countryNameEn = "Personal",
                flag = "⭐",
                delayMs = 0,
                protocol = "vmess",
                network = net,
                security = sec,
                protoLabel = "VMESS · ${sec.uppercase()}",
                host = host,
                port = port,
                exitIp = host,
                uri = raw,
                xrayOutbound = outbound,
                isPersonal = true
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun buildStreamSettings(
        net: String,
        sec: String,
        host: String,
        params: Map<String, String>
    ): JsonObject? {
        val stream = JsonObject().apply {
            addProperty("network", net)
            addProperty("security", sec)
        }

        if (sec == "tls") {
            val sni = params["sni"]?.ifBlank { null } ?: params["host"]?.ifBlank { null } ?: host
            val fp = params["fp"]?.ifBlank { null } ?: "chrome"
            val tlsSettings = JsonObject().apply {
                addProperty("serverName", sni)
                addProperty("fingerprint", fp)
                val alpnRaw = params["alpn"].orEmpty()
                if (alpnRaw.isNotBlank()) {
                    val arr = JsonArray()
                    alpnRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.add(it) }
                    if (arr.size() > 0) add("alpn", arr)
                }
            }
            stream.add("tlsSettings", tlsSettings)
        } else if (sec == "reality") {
            val pbk = params["pbk"]?.trim().orEmpty()
            val sni = params["sni"]?.trim().orEmpty()
            if (pbk.isBlank() || sni.isBlank()) return null
            val realitySettings = JsonObject().apply {
                addProperty("serverName", sni)
                addProperty("fingerprint", params["fp"]?.ifBlank { null } ?: "chrome")
                addProperty("publicKey", pbk)
                addProperty("shortId", params["sid"]?.trim().orEmpty())
                addProperty("spiderX", params["spx"]?.ifBlank { null } ?: "/")
            }
            stream.add("realitySettings", realitySettings)
        }

        when (net) {
            "ws" -> {
                val ws = JsonObject().apply {
                    addProperty("path", params["path"]?.ifBlank { null } ?: "/")
                    addProperty("host", params["host"]?.ifBlank { null } ?: params["sni"]?.ifBlank { null } ?: host)
                }
                stream.add("wsSettings", ws)
            }
            "grpc" -> {
                val grpc = JsonObject().apply {
                    addProperty("serviceName", params["servicename"] ?: params["serviceName"] ?: "")
                    addProperty("multiMode", params["mode"] == "multi")
                }
                stream.add("grpcSettings", grpc)
            }
            "xhttp" -> {
                val xhttp = JsonObject().apply {
                    addProperty("path", params["path"]?.ifBlank { null } ?: "/")
                    addProperty("host", params["host"] ?: "")
                    addProperty("mode", params["mode"]?.ifBlank { null } ?: "auto")
                }
                stream.add("xhttpSettings", xhttp)
            }
            "httpupgrade" -> {
                val hu = JsonObject().apply {
                    addProperty("path", params["path"]?.ifBlank { null } ?: "/")
                    addProperty("host", params["host"]?.ifBlank { null } ?: params["sni"]?.ifBlank { null } ?: host)
                }
                stream.add("httpupgradeSettings", hu)
            }
        }
        return stream
    }

    private fun queryMap(uri: Uri): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (name in uri.queryParameterNames) {
            val value = uri.getQueryParameter(name) ?: continue
            map[name.lowercase()] = value
        }
        return map
    }

    private fun decodeUrl(value: String): String {
        return try {
            URLDecoder.decode(value, "UTF-8")
        } catch (_: Exception) {
            value
        }
    }
}
