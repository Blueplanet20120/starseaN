// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.mode

import engine.network.NetworkDefaults
import engine.root.config.RootConfigBuildContext
import engine.root.config.RootModeStartConfig
import engine.root.config.bpf2SocksBridgePortValue
import engine.root.config.buildStarseadConfig
import engine.root.daemon.config.StarseadBpf2SocksHelper
import engine.root.daemon.config.StarseadMode
import engine.root.daemon.config.StarseadModeOptions

private const val RootBpf2SocksListenAddress = NetworkDefaults.IPV4_ANY_ADDRESS

internal fun RootConfigBuildContext.buildBpf2SocksStartConfig(): RootModeStartConfig {
    val appState = this.appState
    val bridgePort = appState.bpf2SocksBridgePortValue()
    require(bridgePort != bridgeOptions.port) { "BPF bridge and SOCKS5 ports must differ" }
    val rootStartConfig = buildRootStartConfig(statsApiConfig = statsApiConfig)
    val iptablesConfig = buildRootIptablesConfig()
        .copy(enableEbpfRules = true)
    return RootModeStartConfig(
        root = rootStartConfig,
        localProxyOptions = localProxyOptions,
        starseadConfig = rootStartConfig.buildStarseadConfig(
            mode = StarseadMode.Bpf2Socks,
            iptablesConfig = iptablesConfig,
            virtualInterfaces = emptyList(),
            modeOptions = StarseadModeOptions(transparentPort = null, tunnelName = null),
            helper = StarseadBpf2SocksHelper(
                executablePath = rootStartConfig.runtimePaths.bpf2SocksExecutablePath,
                bridgeListenAddress = RootBpf2SocksListenAddress,
                bridgePort = bridgePort,
                socksHost = bridgeOptions.listenAddress,
                socksPort = bridgeOptions.port,
                flowMetadataToken = bridgeOptions.password,
            ),
        ),
    )
}
