// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package features.proxy.server.usecase.importer

import features.logs.AndroidAppLogger
import features.proxy.server.model.InvalidTlsPinException
import features.proxy.server.model.ParsedProxyUrl
import features.proxy.server.model.ProxyServer
import features.proxy.server.model.ProxyServerConstants
import features.proxy.server.model.setCertificatePin
import features.proxy.server.usecase.ProxyServerImportContext
import features.proxy.server.usecase.ProxyServerImportResult
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.coroutineScope

internal suspend fun parseProxyServersFromUrls(
    text: String,
    context: ProxyServerImportContext,
): ProxyServerImportResult = coroutineScope {
    val source = context.source
    val seenUrls = linkedSetOf<String>()
    val candidates = mutableListOf<ProxyUrlImportCandidate>()
    var urlCount = 0
    var failedCount = 0
    val pending = mutableMapOf<Int, Deferred<String?>>()

    fun importCandidate(url: String): Boolean {
        if (!seenUrls.add(url)) return true
        if (url.startsWith(V2rayNSharePrefix, ignoreCase = true)) {
            val candidate = runCatching { parseV2rayNImportCandidate(url, urlCount) }.getOrElse {
                failedCount++
                null
            }
            urlCount += 1
            candidate?.let(candidates::add)
            return candidate != null
        }
        val result = parseProxyServerUrl(url.withMihomoProviderUrlOverrides(context.mihomoProviderOptions))
        urlCount += 1
        val parsed = result.getOrElse { error ->
            if (error !is InvalidTlsPinException) {
                failedCount++
                return false
            }
            // Do not retry an invalid pin as an embedded URL with the last comma removed.
            context.tlsPins.skipInvalid()
            return true
        }
        if (parsed.needsTlsPin) {
            pending[candidates.size] = context.tlsPins.request(this, parsed.server) ?: return true
        }
        candidates += ProxyUrlImportCandidate(parsed.server)
        return true
    }

    text.lineSequence().forEach { rawLine ->
        val line = rawLine.trim().trimStart(ImportByteOrderMark)
        if (line.isBlank()) return@forEach

        if (line.startsWithProxyServerScheme()) {
            if (importCandidate(line)) return@forEach
        }

        line.embeddedProxyServerUrls()
            .filterNot { url -> url == line }
            .forEach { url ->
                importCandidate(url)
            }
    }

    // Resolve in input order before assigning v2rayN group and chain member indexes.
    val ready = if (pending.isEmpty()) candidates else candidates.filterIndexed { index, candidate ->
        val probe = pending[index] ?: return@filterIndexed true
        val pin = context.tlsPins.awaitPin(probe) ?: return@filterIndexed false
        candidate.server.setCertificatePin(pin)
        true
    }
    if (failedCount > 0) {
        AndroidAppLogger.warn(
            ProxyServerImportLogTag,
            "Proxy link import skipped entries | source=${source.logName} skipped=$failedCount total=$urlCount",
        )
    }
    ProxyServerImportResult(
        urlCount = urlCount,
        servers = resolveV2rayNImportCandidates(ready)
            .applyMihomoProviderServerOptions(context.mihomoProviderOptions),
    )
}

private fun parseProxyServerUrl(url: String): Result<ParsedProxyUrl> {
    return runCatching {
        val parsed = ProxyServer.parseForImport(url)
        val issues = parsed.server.validateBasic()
        if (issues.isNotEmpty()) {
            throw IllegalArgumentException("Basic validation failed: ${issues.joinToString { it.error.name }}")
        }
        parsed
    }
}

private fun String.embeddedProxyServerUrls(): Sequence<String> {
    return ProxyServerUrlRegex.findAll(this)
        .map { match -> match.value.trimEnd(',', ';') }
}

private fun String.startsWithProxyServerScheme(): Boolean {
    val lower = lowercase()
    return ProxyServerUrlPrefixes.any { prefix -> lower.startsWith(prefix) }
}

private val ProxyServerUrlPrefixes = listOf(
    V2rayNSharePrefix,
    "${ProxyServerConstants.PROTOCOL_HTTP}://",
    "${ProxyServerConstants.PROTOCOL_SOCKS}://",
    "${ProxyServerConstants.PROTOCOL_SOCKS4}://",
    "${ProxyServerConstants.PROTOCOL_SOCKS5}://",
    "${ProxyServerConstants.PROTOCOL_SS}://",
    "${ProxyServerConstants.PROTOCOL_VMESS}://",
    "${ProxyServerConstants.PROTOCOL_VLESS}://",
    "${ProxyServerConstants.PROTOCOL_TROJAN}://",
    "${ProxyServerConstants.PROTOCOL_HY2}://",
    "${ProxyServerConstants.PROTOCOL_HYSTERIA2}://",
    "${ProxyServerConstants.PROTOCOL_WIREGUARD}://",
    "${ProxyServerConstants.PROTOCOL_MASQUE}://",
)

private val ProxyServerUrlRegex = Regex(
    "(?i)\\b(?:http|socks|socks4|socks5|ss|vmess|vless|v2rayn|trojan|hy2|hysteria2|wireguard|masque)://[^\\s<>\"']+",
)

private const val ProxyServerImportLogTag = "ProxyServerImport"
