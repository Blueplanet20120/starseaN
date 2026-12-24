// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.mode

import app.rootIpv6DataPathEnabled
import engine.root.config.RootConfigBuildContext
import engine.root.config.RootModeStartConfig
import engine.root.config.buildStarseadConfig
import engine.root.daemon.config.StarseadHevSocks5TunnelHelper
import engine.root.daemon.config.StarseadMode
import engine.root.daemon.config.StarseadModeOptions
import engine.vpn.toTunOptions

internal fun RootConfigBuildContext.buildTun2SocksStartConfig(): RootModeStartConfig {
    val appState = this.appState
    val tunOptions = appState.toTunOptions()
    val iptablesConfig = buildRootIptablesConfig()
    val rootStartConfig = buildRootStartConfig(statsApiConfig = statsApiConfig)
    return RootModeStartConfig(
        root = rootStartConfig,
        localProxyOptions = localProxyOptions,
        starseadConfig = rootStartConfig.buildStarseadConfig(
            mode = StarseadMode.Tun2Socks,
            iptablesConfig = iptablesConfig,
            virtualInterfaces = listOf("starsea0"),
            modeOptions = StarseadModeOptions(
                transparentPort = null,
                tunnelName = null,
            ),
            helper = StarseadHevSocks5TunnelHelper(
                executablePath = rootStartConfig.runtimePaths.hevSocks5TunnelExecutablePath,
                socksHost = bridgeOptions.listenAddress,
                socksPort = bridgeOptions.port,
                flowMetadataToken = bridgeOptions.password,
                tunnelName = "starsea0",
                mtu = tunOptions.mtu,
                ipv4Address = tunOptions.ipv4Address.address,
                ipv6Address = tunOptions.ipv6Address.address.takeIf {
                    appState.rootIpv6DataPathEnabled
                },
                multiQueue = true,
                tcpFastOpen = true,
            ),
        ),
    )
}
