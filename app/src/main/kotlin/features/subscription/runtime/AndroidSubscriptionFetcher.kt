// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package features.subscription.runtime

import android.content.Context
import data.AppSettingsPreferences
import features.subscription.DefaultSubscriptionUserAgent
import features.subscription.resolveSubscriptionRequestHeaders
import features.subscription.SubscriptionHttpException
import engine.proxy.LocalProxyLoopbackAddress
import engine.proxy.LocalProxyOptions
import engine.proxy.LocalProxyRuntime
import features.proxy.server.usecase.readProxyServerImportText
import features.proxy.server.usecase.requireProxyServerImportSize
import java.io.IOException
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import utils.decodeContentDispositionFilename
import utils.runCancellableHttpRequest
import utils.encodeBase64
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.IDN
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URI
import java.net.URL

internal class AndroidSubscriptionFetcher(
    private val installationHwid: String,
    private val ageCrypto: SubscriptionAgeCrypto,
) {
    constructor(context: Context) : this(
        installationHwid = AppSettingsPreferences(context.applicationContext).getOrCreateSubscriptionHwid(),
        ageCrypto = KageSubscriptionAgeCrypto,
    )

    suspend fun fetch(
        url: String,
        userAgent: String,
        options: AndroidSubscriptionFetchOptions,
    ): String = fetchSubscription(url, userAgent, options).text

    suspend fun fetchSubscription(
        url: String,
        userAgent: String,
        options: AndroidSubscriptionFetchOptions,
    ): AndroidSubscriptionResponse {
        val proxy = options.toProxy()
        return runCancellableHttpRequest { track ->
            val requestCredentials = options.toRequestCredentials(
                installationHwid = installationHwid,
                ageCrypto = ageCrypto,
            )
            proxy.withAuthenticator {
                fetchWithRedirects(
                    track = track,
                    url = url.toIdnUrl(),
                    userAgent = userAgent.ifBlank { DefaultSubscriptionUserAgent },
                    requestCredentials = requestCredentials,
                    proxy = proxy,
                    headers = options.headers,
                )
            }.let { response ->
                response.copy(
                    text = response.text.decryptAgeArmoredOrPassThrough(
                        secretKey = options.ageSecretKey,
                        ageCrypto = ageCrypto,
                    ),
                )
            }
        }
    }
}

internal data class AndroidSubscriptionResponse(
    val text: String,
    val remoteName: String? = null,
)

internal data class AndroidSubscriptionFetchOptions(
    val useRunningProxy: Boolean = false,
    val fallbackProxy: () -> LocalProxyOptions? = { null },
    val requestHeaders: Map<String, String>? = null,
    val ageSecretKey: String = "",
    val headers: Map<String, List<String>> = emptyMap(),
)

private data class SubscriptionRequestCredentials(
    val headers: Map<String, String>,
    val agePublicKey: String?,
)

internal data class AndroidSubscriptionProxy(
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
)

private const val MaxRedirects = 3
private val ProxyAuthenticatorLock = Any()

internal suspend fun AndroidSubscriptionFetchOptions.toProxy(): AndroidSubscriptionProxy? {
    if (!useRunningProxy) return null
    val runtimeOptions = availableLocalProxy(fallbackProxy) ?: return null
    return AndroidSubscriptionProxy(
        host = LocalProxyLoopbackAddress,
        port = runtimeOptions.port,
        username = runtimeOptions.username,
        password = runtimeOptions.password,
    )
}

/** Probe the running listener first. Only load the configured fallback if it is needed. */
private suspend fun availableLocalProxy(
    fallback: () -> LocalProxyOptions?,
): LocalProxyOptions? = withContext(Dispatchers.IO) {
    val runtime = LocalProxyRuntime.current()
    if (runtime != null && runtime.acceptsSocksAuthentication()) return@withContext runtime

    ensureActive()
    val configured = fallback()
    configured?.takeIf { it != runtime && it.acceptsSocksAuthentication() }
}

private fun LocalProxyOptions.acceptsSocksAuthentication(): Boolean {
    if (port !in 1..65535) return false
    val requiresAuthentication = username.isNotBlank()
    val userBytes = username.toByteArray(Charsets.UTF_8)
    val passwordBytes = password.toByteArray(Charsets.UTF_8)
    if (requiresAuthentication && (userBytes.size > 255 || passwordBytes.size > 255)) return false

    return try {
        Socket().use { socket ->
            socket.soTimeout = ProxyProbeTimeoutMillis
            socket.connect(
                InetSocketAddress(LocalProxyLoopbackAddress, port),
                ProxyProbeTimeoutMillis,
            )
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val method = if (requiresAuthentication) 2 else 0
            output.write(byteArrayOf(5, 1, method.toByte()))
            output.flush()
            if (input.read() != 5 || input.read() != method) return@use false
            if (!requiresAuthentication) return@use true

            output.write(byteArrayOf(1, userBytes.size.toByte()))
            output.write(userBytes)
            output.write(passwordBytes.size)
            output.write(passwordBytes)
            output.flush()
            input.read() == 1 && input.read() == 0
        }
    } catch (_: IOException) {
        false
    }
}

private const val ProxyProbeTimeoutMillis = 500

private fun fetchWithRedirects(
    track: (HttpURLConnection) -> Unit,
    url: String,
    userAgent: String,
    requestCredentials: SubscriptionRequestCredentials,
    proxy: AndroidSubscriptionProxy?,
    headers: Map<String, List<String>>,
): AndroidSubscriptionResponse {
    var currentUrl = url
    var currentHeaders = headers
    repeat(MaxRedirects) {
        val connection = currentUrl.toConnection(proxy)
        try {
            track(connection)
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Connection", "close")
            requestCredentials.headers.forEach { (name, value) ->
                connection.setRequestProperty(name, value)
            }
            requestCredentials.agePublicKey?.let { publicKey ->
                connection.setRequestProperty("X-Age-Public-Key", publicKey)
            }
            connection.setEmbeddedBasicAuth(currentUrl)
            currentHeaders.forEach { (name, values) ->
                values.forEachIndexed { index, value ->
                    if (index == 0) connection.setRequestProperty(name, value)
                    else connection.addRequestProperty(name, value)
                }
            }

            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                    ?: error("Redirect location missing")
                val nextUrl = URI(currentUrl).resolve(location).toString()
                if (!sameSubscriptionOrigin(currentUrl, nextUrl)) {
                    currentHeaders = emptyMap()
                }
                currentUrl = nextUrl
                return@repeat
            }
            if (code !in 200..299) {
                throw SubscriptionHttpException(code)
            }
            requireProxyServerImportSize(connection.contentLengthLong)
            return AndroidSubscriptionResponse(
                text = connection.inputStream.use { it.readProxyServerImportText() },
                remoteName = decodeContentDispositionFilename(connection.getHeaderField("Content-Disposition")),
            )
        } finally {
            connection.disconnect()
        }
    }
    error("Too many redirects")
}

private fun sameSubscriptionOrigin(first: String, second: String): Boolean {
    val a = URI(first)
    val b = URI(second)
    fun URI.effectivePort(): Int = if (port >= 0) port else if (scheme.equals("https", true)) 443 else 80
    return a.scheme.equals(b.scheme, true) && a.host.equals(b.host, true) && a.effectivePort() == b.effectivePort()
}

private fun AndroidSubscriptionFetchOptions.toRequestCredentials(
    installationHwid: String,
    ageCrypto: SubscriptionAgeCrypto,
): SubscriptionRequestCredentials {
    val secretKey = ageSecretKey.trim()
    return SubscriptionRequestCredentials(
        headers = resolveSubscriptionRequestHeaders(requestHeaders) { installationHwid },
        agePublicKey = secretKey.takeIf(String::isNotEmpty)?.let(ageCrypto::publicKey),
    )
}

private fun String.decryptAgeArmoredOrPassThrough(
    secretKey: String,
    ageCrypto: SubscriptionAgeCrypto,
): String {
    if (!trimStart().startsWith(AgeArmorHeader)) return this
    val normalizedSecretKey = secretKey.trim()
    require(normalizedSecretKey.isNotEmpty()) {
        "Age-encrypted subscription requires a secret key"
    }
    return ageCrypto.decryptArmored(this, normalizedSecretKey)
}

private fun String.toConnection(proxy: AndroidSubscriptionProxy?): HttpURLConnection {
    val connection = if (proxy == null) {
        URI(this).toURL().openConnection()
    } else {
        URI(this).toURL().openConnection(proxy.toJavaProxy())
    }
    return (connection as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 60_000
        instanceFollowRedirects = false
        requestMethod = "GET"
    }
}

private fun AndroidSubscriptionProxy.toJavaProxy(): Proxy {
    return Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))
}

private inline fun <T> AndroidSubscriptionProxy?.withAuthenticator(block: () -> T): T {
    if (this == null || username.isBlank()) return block()
    synchronized(ProxyAuthenticatorLock) {
        Authenticator.setDefault(toAuthenticator())
        return try {
            block()
        } finally {
            Authenticator.setDefault(null)
        }
    }
}

private fun AndroidSubscriptionProxy.toAuthenticator(): Authenticator {
    return object : Authenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? {
            if (requestingHost != host || requestingPort != port) return null
            return PasswordAuthentication(username, password.toCharArray())
        }
    }
}

private fun HttpURLConnection.setEmbeddedBasicAuth(rawUrl: String) {
    val userInfo = runCatching { URL(rawUrl).userInfo }.getOrNull() ?: return
    val parts = userInfo.split(":", limit = 2)
    val user = parts.getOrElse(0) { "" }
    val password = parts.getOrElse(1) { "" }
    val token = "$user:$password".encodeBase64()
    setRequestProperty("Authorization", "Basic $token")
}

private fun String.toIdnUrl(): String {
    val parsedUrl = URL(this)
    val host = parsedUrl.host
    val asciiHost = IDN.toASCII(host, IDN.ALLOW_UNASSIGNED)
    return if (host == asciiHost) this else replace(host, asciiHost)
}

private const val AgeArmorHeader = "-----BEGIN AGE ENCRYPTED FILE-----"
