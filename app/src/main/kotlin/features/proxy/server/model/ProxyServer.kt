// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package features.proxy.server.model

import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.parsing.ParseException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNames
import utils.decodeFlexibleBase64OrNull
import utils.encodeUrlSafeBase64OptionalPadding
import utils.toProxyUrlRemarks

object ProxyServerConstants {
    const val PROTOCOL_HTTP = "http"
    const val PROTOCOL_SOCKS = "socks"
    const val PROTOCOL_SOCKS4 = "socks4"
    const val PROTOCOL_SOCKS5 = "socks5"
    const val PROTOCOL_SS = "ss"
    const val PROTOCOL_VMESS = "vmess"
    const val PROTOCOL_VLESS = "vless"
    const val PROTOCOL_TROJAN = "trojan"
    const val PROTOCOL_HYSTERIA2 = "hysteria2"
    const val PROTOCOL_HY2 = "hy2"
    const val PROTOCOL_WIREGUARD = "wireguard"
    const val PROTOCOL_MASQUE = "masque"
    const val PROTOCOL_STRATEGY_GROUP = "strategy-group"
    const val PROTOCOL_CHAIN_PROXY = "chain-proxy"
    const val PROTOCOL_CUSTOM = "custom"
}

@Serializable
data class ProxyServerInfo(
    val remarks: String,
    val address: String,
    val protocol: String,
)

interface ProxyServer<T : ProxyServer<T>> {
    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun parse(str: String): ProxyServer<*> {
            val parsed = parseForImport(str)
            require(!parsed.needsTlsPin) { "Missing TLS certificate pin" }
            return parsed.server
        }

        internal fun parseForImport(str: String): ParsedProxyUrl {
            val value = str.trim()
            parseLegacyProxyServerUrl(value)?.let { server ->
                return server
            }
            val scheme = value.substringBefore("://")
            if (scheme.equals(ProxyServerConstants.PROTOCOL_HY2, ignoreCase = true) ||
                scheme.equals(ProxyServerConstants.PROTOCOL_HYSTERIA2, ignoreCase = true)
            ) {
                val parsed = parseHysteria2Url(value)
                return Hysteria2().parse(parsed).withUrlPins(parsed.url)
            }

            val url = Url(value)
            val server = when (url.protocol.name) {
                ProxyServerConstants.PROTOCOL_HTTP -> HTTP().parse(url)
                ProxyServerConstants.PROTOCOL_SOCKS,
                ProxyServerConstants.PROTOCOL_SOCKS4,
                ProxyServerConstants.PROTOCOL_SOCKS5 -> Socks().parse(url)
                ProxyServerConstants.PROTOCOL_SS -> Shadowsocks().parse(url)
                ProxyServerConstants.PROTOCOL_VMESS -> {
                    if (url.user == null) {
                        val originJson = url.host.decodeProxyUrlBase64().decodeToString()
                        return decodeLegacyVMess(originJson)
                    } else {
                        VMess().parse(url)
                    }
                }

                ProxyServerConstants.PROTOCOL_VLESS -> VLESS().parse(url)
                ProxyServerConstants.PROTOCOL_TROJAN -> Trojan().parse(url)
                ProxyServerConstants.PROTOCOL_HY2, ProxyServerConstants.PROTOCOL_HYSTERIA2 -> Hysteria2().parse(url)
                ProxyServerConstants.PROTOCOL_WIREGUARD -> Wireguard().parse(url)
                ProxyServerConstants.PROTOCOL_MASQUE -> Masque().parse(url)
                else -> {
                    unsupportedProxyServerUrl(url)
                }
            }
            return server.withUrlPins(url)
        }

        private fun parseLegacyProxyServerUrl(value: String): ParsedProxyUrl? {
            val scheme = value.substringBefore("://", missingDelimiterValue = "")
            val payload = value.substringAfter("://", missingDelimiterValue = "")
            val body = payload.substringBefore("#")
            if (body.isBlank()) return null
            return when {
                scheme.equals(ProxyServerConstants.PROTOCOL_VMESS, ignoreCase = true) &&
                    !body.contains('@') &&
                    !body.contains('?') -> {
                    val originJson = body.decodeProxyUrlBase64().decodeToString()
                    decodeLegacyVMess(originJson)
                }

                scheme.equals(ProxyServerConstants.PROTOCOL_SS, ignoreCase = true) &&
                    !body.contains('@') -> {
                    val remarks = payload.substringAfter("#", missingDelimiterValue = "").toProxyUrlRemarks()
                    val decoded = body.decodeProxyUrlBase64().decodeToString()
                    ParsedProxyUrl(Shadowsocks().parseLegacy(decoded, remarks))
                }

                else -> null
            }
        }
    }

    fun getInfo(): ProxyServerInfo
    fun toXrayOutbound(tag: String): OutboundObject
    fun update(other: ProxyServer<*>)
    fun validateBasic(): List<ProxyServerValidationIssue>
    fun validateFull(): List<ProxyServerValidationIssue>
}

internal val ProxyUrlInsecureKeys = setOf(
    "insecure", "allowInsecure", "allow_insecure", "allow-insecure", "skip-cert-verify", "skip_cert_verify",
)

internal fun String.isEnabledFlag(): Boolean = trim().lowercase() in setOf("1", "true", "yes", "on")

internal class InvalidTlsPinException : IllegalArgumentException("Invalid or conflicting TLS certificate pins")

/** Keep unresolved pins out of stored profiles and ordinary, synchronous URL parsing. */
internal class ParsedProxyUrl(val server: ProxyServer<*>, val needsTlsPin: Boolean = false)

private fun Url.hasInsecureTlsFlag(): Boolean =
    ProxyUrlInsecureKeys.any { key -> parameters.getAll(key).orEmpty().any(String::isEnabledFlag) }

private fun ProxyServer<*>.withUrlPins(url: Url): ParsedProxyUrl {
    // MASQUE ignores insecure. An automatic certificate pin would replace WARP's public key check.
    if (this is Masque || !url.hasInsecureTlsFlag()) return ParsedProxyUrl(this)
    // Links without TLS keep importing as before; there is no certificate to pin.
    if (this !is Hysteria2 && tlsParameters == null) return ParsedProxyUrl(this)
    val parameters = url.parameters
    val pins = listOf("pcs", "pinSHA256").flatMap { key ->
        val values = parameters.getAll(key) ?: return@flatMap emptyList()
        if (values.isEmpty()) throw InvalidTlsPinException()
        values
    }
    return withTlsPins(pins)
}

internal val ProxyServer<*>.tlsParameters: V2RayParameters?
    get() = when (this) {
        is VLESS -> parms
        is VMess -> parms
        is Trojan -> parms
        else -> null
    }?.takeIf { it.security == "tls" }

internal fun ProxyServer<*>.setCertificatePin(pin: String) {
    if (this is Hysteria2) pinSHA256 = pin else requireNotNull(tlsParameters).pcs = pin
}

internal fun ProxyServer<*>.withTlsPins(pins: List<String>): ParsedProxyUrl {
    if (this !is Hysteria2 && tlsParameters == null) throw InvalidTlsPinException()
    if (pins.isEmpty()) return ParsedProxyUrl(this, needsTlsPin = true)

    // Xray accepts several fingerprints and OpenSSL notation. Compare normalized sets
    // so spelling and order cannot turn equivalent aliases into a conflict.
    val normalized = pins.map { list ->
        list.split(',').map { pin ->
            pin.normalizedSha256PinOrNull() ?: throw InvalidTlsPinException()
        }.toSet()
    }
    if (normalized.distinct().size != 1) throw InvalidTlsPinException()
    setCertificatePin(pins.first())
    return ParsedProxyUrl(this)
}

internal fun String.decodeProxyUrlBase64(): ByteArray {
    return decodeFlexibleBase64OrNull()
        ?: throw IllegalArgumentException("Bad proxy URL base64")
}

internal fun ByteArray.encodeProxyUrlBase64(): String {
    return encodeUrlSafeBase64OptionalPadding()
}

interface UrlProxyServer<T : UrlProxyServer<T>> : ProxyServer<T> {
    fun parse(url: Url): T
    fun getUrl(): String
}

fun ProxyServer<*>.isCompositeProxyServer(): Boolean {
    return this is StrategyGroup || this is ChainProxy
}

fun ProxyServer<*>.isCustomProxyServer(): Boolean {
    return this is Custom
}

internal fun ProxyServer<*>.isChainMember(): Boolean =
    !isCompositeProxyServer() && !isCustomProxyServer()

fun ProxyServer<*>.getUrlOrNull(): String? {
    return (this as? UrlProxyServer<*>)?.getUrl()
}

fun ProxyServer<*>.getCopyTextOrNull(): String? {
    return when (this) {
        is Custom -> configJson
        is UrlProxyServer<*> -> getUrl()
        else -> null
    }
}

internal fun URLBuilder.setProxyUrlHost(value: String) {
    val normalized = value.toProxyUrlHost()
    host = if (normalized.contains(':')) "[$normalized]" else normalized
}

internal fun Url.proxyUrlHost(): String {
    return host.toProxyUrlHost()
}

private fun String.toProxyUrlHost(): String {
    return trim().removeSurrounding("[", "]")
}

internal fun proxyServerTypeMismatch(): Nothing {
    throw IllegalArgumentException("Proxy server type mismatch")
}

internal fun unsupportedProxyServerUrl(url: Url): Nothing {
    throw ParseException("Unsupported ProxyServer url protocol: ${url.protocol.name}")
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class V2RayParameters(
    // standard
    var type: String = "raw",
    var security: String = "none",
    var path: String? = null,
    var host: String? = null,
    var headers: String? = null,
    var mtu: String? = null,
    var tti: String? = null,
    var seed: String? = null,
    var serviceName: String? = null,
    var mode: String? = null,
    var authority: String? = null,
    var extra: String? = null,
    var fm: String? = null,
    var fp: String? = null,
    var sni: String? = null,
    var alpn: String? = null,
    var ech: String? = null,
    var pcs: String? = null,
    var vcn: String? = null,
    var pbk: String? = null,
    var sid: String? = null,
    var pqv: String? = null,
    var spx: String? = null,
    // v2rayN
    var headerType: String? = "none",
    // XDRIVE
    var xdriveService: String? = null,
    @JsonNames("xdriveRemoteFolder")
    var xdriveEndpoint: String? = null,
    var xdriveSecrets: String? = null,
    var xdriveExtra: String? = null,
) {
    fun parse(url: Url, defaultType: String, defaultSecurity: String): V2RayParameters {
        this.type = url.parameters["type"].toCanonicalV2RayTransportType(defaultType)
        this.security = url.parameters["security"] ?: defaultSecurity
        this.fm = url.parameters["fm"]
        when (this.type) {
            V2RayTransportRaw -> {
                this.headerType = url.parameters["headerType"] ?: "none"
                this.host = url.parameters["host"]
            }

            V2RayTransportMkcp -> {
                this.headerType = url.parameters["headerType"] ?: "none"
                this.host = url.parameters["host"]
                this.mtu = url.parameters["mtu"]
                this.tti = url.parameters["tti"]
                this.seed = url.parameters["seed"]
            }

            V2RayTransportWebSocket -> {
                this.path = url.parameters["path"].appendWebSocketEarlyData(
                    ed = url.parameters["ed"],
                    eh = url.parameters["eh"],
                )
                this.host = url.parameters["host"]
                this.headers = url.parameters["headers"]
            }

            V2RayTransportHttpUpgrade -> {
                this.path = url.parameters["path"]
                this.host = url.parameters["host"]
                this.headers = url.parameters["headers"]
            }

            V2RayTransportGrpc -> {
                this.mode = url.parameters["mode"] ?: "gun"
                this.authority = url.parameters["authority"]
                this.serviceName = url.parameters["serviceName"]
            }

            V2RayTransportXhttp -> {
                this.path = url.parameters["path"]
                this.host = url.parameters["host"]
                this.mode = url.parameters["mode"]
                this.extra = url.parameters["extra"]
            }

            "http", "h2", "h3" -> {}
            else -> {}
        }
        when (this.security) {
            "none" -> {}
            "tls" -> {
                this.fp = url.parameters["fp"]
                this.sni = url.parameters["sni"]
                this.alpn = url.parameters["alpn"]
                this.ech = url.parameters["ech"]
                this.pcs = url.parameters["pcs"]
                this.vcn = url.parameters["vcn"]
            }

            "reality" -> {
                this.fp = url.parameters["fp"] ?: "chrome"
                this.sni = url.parameters["sni"]
                this.pbk = url.parameters["pbk"]
                this.sid = url.parameters["sid"]
                this.pqv = url.parameters["pqv"]
                this.spx = url.parameters["spx"]
            }

            else -> {}
        }
        return this
    }

    fun get(): Parameters {
        val transportType = type.toV2RayTransportUrlType()
        val securityType = security.ifBlank { "none" }
        return ParametersBuilder().apply {
            appendIfNotBlank("type", transportType)
            appendIfNotBlank("security", securityType)
            appendIfNotBlank("fm", this@V2RayParameters.fm)
            when (transportType) {
                "raw" -> {
                    appendIfNotBlank("headerType", this@V2RayParameters.headerType)
                    appendIfNotBlank("host", this@V2RayParameters.host)
                }

                "kcp", "mkcp" -> {
                    appendIfNotBlank("headerType", this@V2RayParameters.headerType)
                    appendIfNotBlank("host", this@V2RayParameters.host)
                    appendIfNotBlank("mtu", this@V2RayParameters.mtu)
                    appendIfNotBlank("tti", this@V2RayParameters.tti)
                    appendIfNotBlank("seed", this@V2RayParameters.seed)
                }

                "ws", "websocket", "httpupgrade" -> {
                    appendIfNotBlank("path", this@V2RayParameters.path)
                    appendIfNotBlank("host", this@V2RayParameters.host)
                    appendIfNotBlank("headers", this@V2RayParameters.headers)
                }

                "grpc" -> {
                    appendIfNotBlank("mode", this@V2RayParameters.mode)
                    appendIfNotBlank("authority", this@V2RayParameters.authority)
                    appendIfNotBlank("serviceName", this@V2RayParameters.serviceName)
                }

                "xhttp", "splithttp" -> {
                    appendIfNotBlank("path", this@V2RayParameters.path)
                    appendIfNotBlank("host", this@V2RayParameters.host)
                    appendIfNotBlank("mode", this@V2RayParameters.mode)
                    appendIfNotBlank("extra", this@V2RayParameters.extra)
                }

                "xdrive" -> Unit
                else -> throw ParseException("Unknown v2ray transport type: $type")
            }
            when (securityType) {
                "none" -> {}
                "tls" -> {
                    appendIfNotBlank("fp", this@V2RayParameters.fp)
                    appendIfNotBlank("sni", this@V2RayParameters.sni)
                    appendIfNotBlank("alpn", this@V2RayParameters.alpn)
                    appendIfNotBlank("ech", this@V2RayParameters.ech)
                    appendIfNotBlank("pcs", this@V2RayParameters.pcs)
                    appendIfNotBlank("vcn", this@V2RayParameters.vcn)
                }

                "reality" -> {
                    appendIfNotBlank("fp", this@V2RayParameters.fp)
                    appendIfNotBlank("sni", this@V2RayParameters.sni)
                    appendIfNotBlank("pbk", this@V2RayParameters.pbk)
                    appendIfNotBlank("sid", this@V2RayParameters.sid)
                    appendIfNotBlank("pqv", this@V2RayParameters.pqv)
                    appendIfNotBlank("spx", this@V2RayParameters.spx)
                }

                else -> throw ParseException("Unknown v2ray security type: $security")
            }
        }.build()
    }
}

private fun ParametersBuilder.appendIfNotBlank(name: String, value: String?) {
    value?.takeIf(String::isNotBlank)?.let { append(name, it) }
}

private fun String?.appendWebSocketEarlyData(ed: String?, eh: String?): String? {
    val rawEarlyData = ed?.trim()?.takeIf(String::isNotBlank) ?: return this
    val earlyData = rawEarlyData.toIntOrNull()
        ?: throw IllegalArgumentException("WebSocket early data must be integer")
    if (earlyData <= 0) return this
    if (!eh.isNullOrBlank() && !eh.equals(WebSocketEarlyDataHeader, ignoreCase = true)) {
        throw IllegalArgumentException("WebSocket early data header is not supported: $eh")
    }
    val path = this?.takeIf(String::isNotBlank) ?: "/"
    val separator = if ('?' in path) "&" else "?"
    return "$path${separator}ed=$earlyData"
}

private const val WebSocketEarlyDataHeader = "Sec-WebSocket-Protocol"
