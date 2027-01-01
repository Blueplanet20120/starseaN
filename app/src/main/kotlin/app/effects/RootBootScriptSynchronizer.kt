// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package app.effects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import app.AppState
import app.modes.isRootRunMode
import data.AndroidAppStateStore
import engine.proxy.withResolvedDynamicLocalProxyPort
import engine.stats.ProxyTrafficStatsRuntimeStore
import engine.xray.XrayObservatorySettings
import features.logs.AndroidAppLogger
import features.proxy.server.model.ProxyServer
import features.routing.model.RouteRule
import features.settings.usecase.RootBootScriptResult
import features.settings.usecase.RootBootScriptUseCase
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun RootBootScriptSynchronizer(
    stateStore: AndroidAppStateStore,
    rootBootScriptUseCase: RootBootScriptUseCase,
) {
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(stateStore, rootBootScriptUseCase, appContext) {
        // The boot script bakes in the stats API port, so a port replaced by a start refreshes it.
        combine(
            stateStore.state,
            ProxyTrafficStatsRuntimeStore.observePort(appContext),
        ) { state, statsApiPort -> state.toRootBootScriptRefresh(statsApiPort) }
            .distinctUntilChanged { previous, next -> previous.signature == next.signature }
            .conflate()
            .collect { refresh ->
                val state = refresh.appState.withResolvedDynamicLocalProxyPort(
                    refresh.appState.proxyServers.firstOrNull { server ->
                        server.id == refresh.appState.selectedProxyServerId
                    },
                )
                if (state != refresh.appState) {
                    stateStore.update { currentState ->
                        if (currentState == refresh.appState) state else currentState
                    }
                    return@collect
                }
                if (!state.enableRootBootScript || !state.runMode.isRootRunMode()) {
                    return@collect
                }
                when (val result = rootBootScriptUseCase.refresh(state)) {
                    RootBootScriptResult.Success -> Unit
                    RootBootScriptResult.MissingServer -> AndroidAppLogger.warn(
                        LogTag,
                        "Skipped ROOT boot script refresh because no proxy server is selected",
                    )
                    RootBootScriptResult.RootUnavailable -> AndroidAppLogger.warn(
                        LogTag,
                        "Skipped ROOT boot script refresh because root access is unavailable",
                    )
                    is RootBootScriptResult.Failed -> Unit
                }
            }
    }
}

private data class RootBootScriptRefresh(
    val appState: AppState,
    val signature: RootBootScriptSignature,
)

private data class RootBootScriptSignature(
    val enabled: Boolean,
    val enableTrafficStatsNotification: Boolean,
    val statsApiPort: Int?,
    val enableAppListEnhancement: Boolean,
    val runMode: Int,
    val selectedProxyServerId: Int,
    val proxyServers: List<RootBootScriptProxyServerState>,
    val enableResolveProxyServerDomain: Boolean,
    val routeDomainStrategy: Int,
    val defaultRouteOutboundTag: String,
    val routeRules: List<RouteRule>,
    val coreLogLevel: Int,
    val enableAccessLog: Boolean,
    val enableSniffing: Boolean,
    val enableSniffingRouteOnly: Boolean,
    val enableMux: Boolean,
    val muxConcurrency: String,
    val muxXudpConcurrency: String,
    val muxXudpProxyUdp443: Int,
    val enableFragment: Boolean,
    val fragmentPackets: String,
    val fragmentLength: String,
    val fragmentInterval: String,
    val enableIpv6: Boolean,
    val enableIpv6Prefer: Boolean,
    val enableFakeDns: Boolean,
    val fakeDnsIpv4Pool: String,
    val proxyDns: List<String>,
    val directDns: List<String>,
    val directDnsDomains: List<String>,
    val enableDirectDnsForProxyServerDomains: Boolean,
    val enableDnsParallelQuery: Boolean,
    val enableDnsServeStale: Boolean,
    val enableDnsValidateRegion: Boolean,
    val dnsUseSystemHosts: Boolean,
    val dnsHosts: List<String>,
    val connectionTestUrl: String,
    val connectionTestConcurrent: Int,
    val observatorySettings: XrayObservatorySettings,
    val localProxyPort: String,
    val enableDynamicLocalProxyPort: Boolean,
    val localProxyListenAllInterfaces: Boolean,
    val localProxyUsername: String,
    val localProxyPassword: String,
    val transparentProxyPort: String,
    val bpf2SocksBridgePort: String,
    val enableRootIpv6Disabler: Boolean,
    val enableRootEbpfRules: Boolean,
    val enableRootEbpfDirectCidrBypass: Boolean,
    val socks5ProxyPort: String,
    val externalInterfaces: List<String>,
    val ignoredInterfaces: List<String>,
    val privateAddressCidrs: List<String>,
    val proxyAppListMode: Int,
    val proxyAppListSelectedApps: List<String>,
)

private data class RootBootScriptProxyServerState(
    val id: Int,
    val groupId: Int,
    val server: ProxyServer<*>,
)

private fun AppState.toRootBootScriptRefresh(statsApiPort: Int?): RootBootScriptRefresh {
    return RootBootScriptRefresh(
        appState = this,
        signature = RootBootScriptSignature(
            enabled = enableRootBootScript,
            enableTrafficStatsNotification = enableTrafficStatsNotification,
            statsApiPort = statsApiPort,
            enableAppListEnhancement = enableAppListEnhancement,
            runMode = runMode,
            selectedProxyServerId = selectedProxyServerId,
            proxyServers = proxyServers.map { proxyServer ->
                RootBootScriptProxyServerState(
                    id = proxyServer.id,
                    groupId = proxyServer.groupId,
                    server = proxyServer.server,
                )
            },
            enableResolveProxyServerDomain = enableResolveProxyServerDomain,
            routeDomainStrategy = routeDomainStrategy,
            defaultRouteOutboundTag = defaultRouteOutboundTag,
            routeRules = routeRules,
            coreLogLevel = coreLogLevel,
            enableAccessLog = enableAccessLog,
            enableSniffing = enableSniffing,
            enableSniffingRouteOnly = enableSniffingRouteOnly,
            enableMux = enableMux,
            muxConcurrency = muxConcurrency,
            muxXudpConcurrency = muxXudpConcurrency,
            muxXudpProxyUdp443 = muxXudpProxyUdp443,
            enableFragment = enableFragment,
            fragmentPackets = fragmentPackets,
            fragmentLength = fragmentLength,
            fragmentInterval = fragmentInterval,
            enableIpv6 = enableIpv6,
            enableIpv6Prefer = enableIpv6Prefer,
            enableFakeDns = enableFakeDns,
            fakeDnsIpv4Pool = fakeDnsIpv4Pool,
            proxyDns = proxyDns,
            directDns = directDns,
            directDnsDomains = directDnsDomains,
            enableDirectDnsForProxyServerDomains = enableDirectDnsForProxyServerDomains,
            enableDnsParallelQuery = enableDnsParallelQuery,
            enableDnsServeStale = enableDnsServeStale,
            enableDnsValidateRegion = enableDnsValidateRegion,
            dnsUseSystemHosts = dnsUseSystemHosts,
            dnsHosts = dnsHosts,
            connectionTestUrl = connectionTestUrl,
            connectionTestConcurrent = connectionTestConcurrent,
            observatorySettings = observatorySettings,
            localProxyPort = localProxyPort,
            enableDynamicLocalProxyPort = enableDynamicLocalProxyPort,
            localProxyListenAllInterfaces = localProxyListenAllInterfaces,
            localProxyUsername = localProxyUsername,
            localProxyPassword = localProxyPassword,
            transparentProxyPort = transparentProxyPort,
            bpf2SocksBridgePort = bpf2SocksBridgePort,
            enableRootIpv6Disabler = enableRootIpv6Disabler,
            enableRootEbpfRules = enableRootEbpfRules,
            enableRootEbpfDirectCidrBypass = enableRootEbpfDirectCidrBypass,
            socks5ProxyPort = socks5ProxyPort,
            externalInterfaces = externalInterfaces,
            ignoredInterfaces = ignoredInterfaces,
            privateAddressCidrs = privateAddressCidrs,
            proxyAppListMode = proxyAppListMode,
            proxyAppListSelectedApps = proxyAppListSelectedApps,
        ),
    )
}

private const val LogTag = "RootBootScript"
