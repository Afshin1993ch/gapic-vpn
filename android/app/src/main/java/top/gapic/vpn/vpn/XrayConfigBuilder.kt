package top.gapic.vpn.vpn

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import top.gapic.vpn.model.ServerItem
import java.net.Inet4Address
import java.net.InetAddress

object XrayConfigBuilder {
    const val LOCAL_SOCKS_PORT = 10808
    private val gson = Gson()
    private val ipv4Regex = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    fun isIpLiteral(host: String): Boolean {
        val h = host.trim().removeSurrounding("[", "]")
        return ipv4Regex.matches(h) || h.contains(":")
    }

    fun resolveHostIps(host: String): List<String> {
        val clean = host.trim().removeSurrounding("[", "]")
        if (clean.isBlank() || isIpLiteral(clean)) return emptyList()
        return try {
            val all = InetAddress.getAllByName(clean)
            val v4 = all.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
            val other = all.filterNot { it is Inet4Address }.mapNotNull { it.hostAddress }
            (v4 + other).distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun hasVisionFlow(server: ServerItem): Boolean {
        val flow = server.xrayOutbound
            ?.getAsJsonObject("settings")
            ?.get("flow")
            ?.asString
            ?.lowercase()
            .orEmpty()
        return flow.contains("vision")
    }

    private fun cloneOutbound(server: ServerItem, tag: String, dialerProxyTag: String? = null): JsonObject {
        val raw = server.xrayOutbound
            ?: throw IllegalArgumentException("کانفیگ Xray برای سرور ${server.name} موجود نیست")
        val copy = raw.deepCopy()
        copy.addProperty("tag", tag)
        if (!dialerProxyTag.isNullOrBlank()) {
            val stream = copy.getAsJsonObject("streamSettings") ?: JsonObject().also { copy.add("streamSettings", it) }
            val sockopt = stream.getAsJsonObject("sockopt") ?: JsonObject().also { stream.add("sockopt", it) }
            sockopt.addProperty("dialerProxy", dialerProxyTag)
        }
        return copy
    }

    /**
     * Lightweight config for Libv2ray.measureOutboundDelay().
     * Supports BOTH direct probes and chained Turbo Bridge probes (Phone -> Bridge -> Target).
     */
    fun buildDelayProbeConfig(
        server: ServerItem,
        resolvedIps: List<String> = emptyList(),
        bridgeServer: ServerItem? = null,
        bridgeResolvedIps: List<String> = emptyList()
    ): String {
        val root = JsonObject()
        root.add("log", JsonObject().apply { addProperty("loglevel", "error") })

        val hosts = JsonObject()
        if (resolvedIps.isNotEmpty() && !isIpLiteral(server.host)) {
            val arr = JsonArray()
            resolvedIps.forEach { arr.add(it) }
            hosts.add(server.host, arr)
        }
        if (bridgeServer != null && bridgeResolvedIps.isNotEmpty() && !isIpLiteral(bridgeServer.host)) {
            val arr = JsonArray()
            bridgeResolvedIps.forEach { arr.add(it) }
            hosts.add(bridgeServer.host, arr)
        }
        if (hosts.size() > 0) {
            root.add("dns", JsonObject().apply {
                add("hosts", hosts)
                add("servers", JsonArray().apply { add("1.1.1.1") })
            })
        }

        val outbounds = JsonArray().apply {
            if (bridgeServer != null) {
                add(cloneOutbound(server, "proxy", dialerProxyTag = "bridge"))
                add(cloneOutbound(bridgeServer, "bridge"))
            } else {
                add(cloneOutbound(server, "proxy"))
            }
            add(buildDirectOutbound())
        }
        root.add("outbounds", outbounds)
        return gson.toJson(root)
    }

    /**
     * Full Android Xray 26.12.22 native TUN config:
     * - Optional Turbo Bridge chaining (dialerProxy -> personal fast VPS)
     * - Blocks UDP 443 (QUIC) so YouTube/Instagram/Chrome immediately use fast TCP
     * - Fast cached DNS (UDP 1.1.1.1 + TCP 8.8.8.8 fallback)
     * - Direct bypass for .ir domains & top Iranian services
     */
    fun buildFullTunnelConfig(
        server: ServerItem,
        resolvedIps: List<String>,
        bridgeServer: ServerItem? = null,
        bridgeResolvedIps: List<String> = emptyList()
    ): String {
        val root = JsonObject()

        root.add("log", JsonObject().apply {
            addProperty("loglevel", "warning")
        })
        root.add("stats", JsonObject())

        root.add("policy", JsonObject().apply {
            add("levels", JsonObject().apply {
                add("8", JsonObject().apply {
                    addProperty("handshake", 4)
                    addProperty("connIdle", 300)
                    addProperty("uplinkOnly", 1)
                    addProperty("downlinkOnly", 1)
                })
            })
            add("system", JsonObject().apply {
                addProperty("statsOutboundUplink", true)
                addProperty("statsOutboundDownlink", true)
            })
        })

        val hosts = JsonObject()
        if (resolvedIps.isNotEmpty() && !isIpLiteral(server.host)) {
            val arr = JsonArray()
            resolvedIps.forEach { arr.add(it) }
            hosts.add(server.host, arr)
        }
        if (bridgeServer != null && bridgeResolvedIps.isNotEmpty() && !isIpLiteral(bridgeServer.host)) {
            val arr = JsonArray()
            bridgeResolvedIps.forEach { arr.add(it) }
            hosts.add(bridgeServer.host, arr)
        }

        val dnsObj = JsonObject().apply {
            addProperty("queryStrategy", "UseIPv4")
            if (hosts.size() > 0) {
                add("hosts", hosts)
            }
            add("servers", JsonArray().apply {
                add("1.1.1.1")
                add("tcp://8.8.8.8")
            })
        }
        root.add("dns", dnsObj)

        val sniffing = JsonObject().apply {
            addProperty("enabled", true)
            add("destOverride", JsonArray().apply {
                add("http")
                add("tls")
                add("quic")
            })
        }

        val inbounds = JsonArray().apply {
            add(JsonObject().apply {
                addProperty("tag", "socks")
                addProperty("listen", "127.0.0.1")
                addProperty("port", LOCAL_SOCKS_PORT)
                addProperty("protocol", "socks")
                add("settings", JsonObject().apply {
                    addProperty("auth", "noauth")
                    addProperty("udp", true)
                    addProperty("userLevel", 8)
                })
                add("sniffing", sniffing.deepCopy())
            })
            add(JsonObject().apply {
                addProperty("tag", "tun")
                addProperty("protocol", "tun")
                add("settings", JsonObject().apply {
                    addProperty("name", "xray0")
                    addProperty("MTU", 1500)
                    addProperty("userLevel", 8)
                })
                add("sniffing", sniffing.deepCopy())
            })
        }
        root.add("inbounds", inbounds)

        val outbounds = JsonArray().apply {
            if (bridgeServer != null) {
                add(cloneOutbound(server, "proxy", dialerProxyTag = "bridge"))
                add(cloneOutbound(bridgeServer, "bridge"))
            } else {
                add(cloneOutbound(server, "proxy"))
            }
            add(buildDirectOutbound())
            add(buildBlockOutbound())
            add(JsonObject().apply {
                addProperty("tag", "dns-out")
                addProperty("protocol", "dns")
            })
        }
        root.add("outbounds", outbounds)

        val rules = JsonArray().apply {
            // 1. Intercept DNS from TUN into Xray's built-in cached DNS resolver
            add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("tun") })
                addProperty("port", 53)
                addProperty("outboundTag", "dns-out")
            })
            // 2. Block UDP 443 (QUIC) — forces YouTube/Instagram/Chrome onto fast TCP immediately!
            add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("network", "udp")
                addProperty("port", 443)
                addProperty("outboundTag", "block")
            })
            // 3. Block BitTorrent
            add(JsonObject().apply {
                addProperty("type", "field")
                add("protocol", JsonArray().apply { add("bittorrent") })
                addProperty("outboundTag", "block")
            })
            // 4. Bypass Iranian domestic sites & apps directly for zero latency
            add(JsonObject().apply {
                addProperty("type", "field")
                add("domain", JsonArray().apply {
                    add("regexp:\\.ir$")
                    add("domain:aparat.com")
                    add("domain:digikala.com")
                    add("domain:bale.ai")
                    add("domain:eitaa.com")
                    add("domain:filimo.com")
                    add("domain:torob.com")
                    add("domain:namava.ir")
                    add("domain:shaparak.ir")
                    add("domain:nobitex.ir")
                    add("domain:rubika.ir")
                    add("domain:snapp.ir")
                    add("domain:divar.ir")
                })
                addProperty("outboundTag", "direct")
            })
            // 5. Local LAN bypass
            add(JsonObject().apply {
                addProperty("type", "field")
                add("ip", JsonArray().apply {
                    add("10.0.0.0/8")
                    add("172.16.0.0/12")
                    add("192.168.0.0/16")
                    add("127.0.0.0/8")
                })
                addProperty("outboundTag", "direct")
            })
            // 6. All remaining traffic goes through VPN proxy
            add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("network", "tcp,udp")
                addProperty("outboundTag", "proxy")
            })
        }
        root.add("routing", JsonObject().apply {
            addProperty("domainStrategy", "AsIs")
            add("rules", rules)
        })

        return gson.toJson(root)
    }

    private fun buildDirectOutbound(): JsonObject {
        return JsonObject().apply {
            addProperty("tag", "direct")
            addProperty("protocol", "freedom")
            add("streamSettings", JsonObject().apply {
                add("sockopt", JsonObject().apply {
                    addProperty("domainStrategy", "UseIP")
                })
            })
        }
    }

    private fun buildBlockOutbound(): JsonObject {
        return JsonObject().apply {
            addProperty("tag", "block")
            addProperty("protocol", "freedom")
            add("settings", JsonObject().apply {
                add("firewall", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("action", "block")
                        add("reply", JsonObject().apply {
                            addProperty("type", "http")
                        })
                    })
                })
            })
        }
    }
}
