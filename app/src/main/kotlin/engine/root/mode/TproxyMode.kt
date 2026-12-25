// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.mode

import app.AppState
import app.rootIpv6DataPathEnabled
import engine.network.NetworkLimits
import engine.network.toPortOrNull
import engine.root.config.RootConfigBuildContext
import engine.root.config.RootModeStartConfig
import engine.root.config.buildStarseadConfig
import engine.root.daemon.config.StarseadMode
import engine.root.daemon.config.StarseadModeOptions
import engine.xray.XrayProtocols
import engine.xray.XrayTags
import engine.xray.transparentPort
import engine.xray.xraySniffing
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun RootConfigBuildContext.buildTproxyStartConfig(): RootModeStartConfig {
    val appState = this.appState
    val tproxyPort = customInbounds?.transparentPort(appState.tproxyPortValue()) ?: appState.tproxyPortValue()
    val iptablesConfig = buildRootIptablesConfig()
    val rootStartConfig = buildRootStartConfig(
        tproxyPort = tproxyPort,
        statsApiConfig = statsApiConfig,
    )
    return RootModeStartConfig(
        root = rootStartConfig,
        localProxyOptions = localProxyOptions,
        starseadConfig = rootStartConfig.buildStarseadConfig(
            mode = StarseadMode.Tproxy,
            iptablesConfig = iptablesConfig,
            virtualInterfaces = emptyList(),
            modeOptions = StarseadModeOptions(
                transparentPort = tproxyPort,
                tunnelName = null,
            ),
        ),
    )
}

internal const val DefaultTproxyPort = NetworkLimits.PORT_MAX

internal fun buildTproxyTunnelInbound(
    appState: AppState,
    port: Int,
): JsonObject {
    return buildJsonObject {
        put("tag", XrayTags.TPROXY_INBOUND)
        if (appState.rootIpv6DataPathEnabled) {
            put("listen", "::")
        }
        put("port", port)
        put("protocol", XrayProtocols.TUNNEL)
        put(
            "settings",
            buildJsonObject {
                put("allowedNetwork", "tcp,udp")
                put("followRedirect", true)
                put("userLevel", 0)
            },
        )
        put(
            "streamSettings",
            buildJsonObject {
                put(
                    "sockopt",
                    buildJsonObject {
                        put("tproxy", "tproxy")
                    },
                )
            },
        )
        if (appState.enableSniffing) {
            put("sniffing", appState.xraySniffing())
        }
    }
}

internal fun AppState.tproxyPortValue(): Int {
    return transparentProxyPort.toPortOrNull() ?: DefaultTproxyPort
}
