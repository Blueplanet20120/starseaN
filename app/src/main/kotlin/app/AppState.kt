// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package app

import app.modes.AppLockTimeoutImmediate
import app.modes.ColorModeSystem
import app.modes.LanguageModeSystem
import app.modes.ProxyAppListModeBlacklist
import app.modes.ProxyAppListModeGlobal
import app.modes.ProxyAppListModeUnset
import app.modes.ProxyAppListModeWhitelist
import app.modes.ProxyServerListLayoutAuto
import app.modes.ProxyServerListSortDefault
import app.modes.RunModeVpnService
import app.modes.isRootRunMode
import app.modes.supportsAppListEnhancement
import engine.network.DefaultFakeIpIpv4Pool
import engine.network.NetworkDefaults
import engine.network.withoutIpv6FakeIpPool
import engine.proxy.DefaultRootSocks5Port
import engine.root.RootModeEngine
import engine.vpn.VpnDefaults
import engine.xray.DefaultDirectDnsDomains
import engine.xray.DefaultFragmentInterval
import engine.xray.DefaultFragmentLength
import engine.xray.DefaultFragmentPackets
import engine.xray.DefaultMuxConcurrency
import engine.xray.DefaultMuxUdp443Mode
import engine.xray.DefaultMuxXudpConcurrency
import engine.xray.XrayObservatorySettings
import features.resources.ResourceFileSourceLoyalsoldierGithub
import features.resources.ResourceFileLoyalsoldierGeoIpUrl
import features.resources.ResourceFileLoyalsoldierGeoSiteUrl
import features.resources.ResourceFileDirectCidrIpv4Url
import features.resources.ResourceFileDirectCidrIpv6Url
import features.resources.ResourceFileV2FlyGeoIpOnlyCnPrivateUrl
import features.routing.model.RouteRule
import java.net.URI

const val DefaultConnectionTestUrl = NetworkDefaults.CONNECTIVITY_CHECK_URL
const val DefaultConnectionTestConcurrent = 16
internal val ConnectionTestConcurrentRange = 1..128

data class AppState(
    val colorMode: Int = ColorModeSystem,
    val languageMode: Int = LanguageModeSystem,
    val seedIndex: Int = 0,
    val hideRecentTasks: Boolean = false,
    val allowScreenshots: Boolean = true,

    val subscriptionGroups: List<SubscriptionGroupState> = DefaultSubscriptionGroups,
    val nextSubscriptionGroupId: Int = 4,
    val enableAllProxyGroup: Boolean = false,
    val enableDeletionConfirmation: Boolean = true,
    val enableAppLock: Boolean = false,
    val hideLauncherIcon: Boolean = false,
    val hideLauncherSecretCode: String = DefaultHideLauncherSecretCode,
    val appLockTimeout: Int = AppLockTimeoutImmediate,

    val runMode: Int = RunModeVpnService,
    val enableResolveProxyServerDomain: Boolean = false,

    val enableVpnLocalDns: Boolean = true,
    val localProxyPort: String = VpnDefaults.LOCAL_PROXY_PORT.toString(),
    val enableDynamicLocalProxyPort: Boolean = false,
    val localProxyListenAllInterfaces: Boolean = false,
    val localProxyUsername: String = "",
    val localProxyPassword: String = "",
    val enableVpnAppBypass: Boolean = false,
    val enableVpnAppendHttpProxy: Boolean = false,
    val enableVpnHevTun: Boolean = false,

    /**
     * Starts the VPN Service by itself after boot, and restores it after an app update. VPN
     * Service mode only: ROOT modes bring their own boot entry ([enableRootBootScript]).
     */
    val enableAutoConnect: Boolean = false,
    val tunMtu: String = VpnDefaults.MTU.toString(),
    val tunVpnDns: String = VpnDefaults.IPV4_DNS,
    val tunIpv4Cidr: String = VpnDefaults.IPV4_CIDR,
    val tunIpv6Cidr: String = VpnDefaults.IPV6_CIDR,

    val proxyServers: List<ProxyServerState> = emptyList(),
    val nextProxyServerId: Int = 10,
    val selectedProxyServerId: Int = 1,
    val proxyServerListLayout: Int = ProxyServerListLayoutAuto,
    val proxyServerListSort: Int = ProxyServerListSortDefault,
    val proxyRunning: Boolean = false,

    val routeDomainStrategy: Int = DefaultRouteDomainStrategy,
    val defaultRouteOutboundTag: String = DefaultRouteOutboundTag,
    val routeRules: List<RouteRule> = DefaultRouteRules,
    val nextRouteRuleId: Int = 10,

    val coreLogLevel: Int = 3,
    val enableAccessLog: Boolean = false,
    val enableResourceAutoUpdate: Boolean = false,
    val enableResourceUpdateViaProxy: Boolean = true,
    val resourceAutoUpdateInterval: String = "24",
    val resourceFileSource: Int = ResourceFileSourceLoyalsoldierGithub,
    val customResourceFileGeoIpUrl: String = ResourceFileLoyalsoldierGeoIpUrl,
    val customResourceFileGeoSiteUrl: String = ResourceFileLoyalsoldierGeoSiteUrl,
    val customResourceFileGeoIpOnlyCnPrivateUrl: String = ResourceFileV2FlyGeoIpOnlyCnPrivateUrl,
    val customResourceFileDirectCidrIpv4Url: String = ResourceFileDirectCidrIpv4Url,
    val customResourceFileDirectCidrIpv6Url: String = ResourceFileDirectCidrIpv6Url,
    val customResourceFiles: List<CustomResourceFileState> = emptyList(),
    val nextCustomResourceFileId: Int = 1,
    val enableSniffing: Boolean = true,
    val enableSniffingRouteOnly: Boolean = true,

    val enableMux: Boolean = false,
    val muxConcurrency: String = DefaultMuxConcurrency,
    val muxXudpConcurrency: String = DefaultMuxXudpConcurrency,
    val muxXudpProxyUdp443: Int = DefaultMuxUdp443Mode,

    val enableFragment: Boolean = false,
    val fragmentPackets: String = DefaultFragmentPackets,
    val fragmentLength: String = DefaultFragmentLength,
    val fragmentInterval: String = DefaultFragmentInterval,

    val connectionTestUrl: String = DefaultConnectionTestUrl,
    val connectionTestConcurrent: Int = DefaultConnectionTestConcurrent,
    val observatorySettings: XrayObservatorySettings = XrayObservatorySettings(),

    val enableTrafficStatsNotification: Boolean = false,
    val enableBroadcastControl: Boolean = false,
    val enableIpv6: Boolean = false,
    val enableIpv6Prefer: Boolean = false,
    val enableFakeDns: Boolean = false,
    val fakeDnsIpv4Pool: String = DefaultFakeIpIpv4Pool,
    val proxyDns: List<String> = VpnDefaults.PROXY_DNS_SERVERS,
    val directDns: List<String> = VpnDefaults.DIRECT_DNS_SERVERS,
    val directDnsDomains: List<String> = DefaultDirectDnsDomains,
    val enableDirectDnsForProxyServerDomains: Boolean = true,
    val enableDnsParallelQuery: Boolean = false,
    val enableDnsServeStale: Boolean = false,
    val enableDnsValidateRegion: Boolean = true,
    val dnsUseSystemHosts: Boolean = false,
    val dnsHosts: List<String> = emptyList(),

    val transparentProxyPort: String = RootModeEngine.DefaultTproxyPort.toString(),
    val enableRootBootScript: Boolean = false,
    val enableAppListEnhancement: Boolean = false,
    val enableRootEbpfRules: Boolean = false,
    val enableRootEbpfDirectCidrBypass: Boolean = false,
    val enableRootIpv6Disabler: Boolean = true,
    val bpf2SocksBridgePort: String = RootModeEngine.DefaultBpf2SocksBridgePort.toString(),
    val socks5ProxyPort: String = DefaultRootSocks5Port.toString(),

    val serviceControl: ServiceControlSettings = ServiceControlSettings(),

    val externalInterfaces: List<String> = emptyList(),
    val ignoredInterfaces: List<String> = emptyList(),
    val privateAddressCidrs: List<String> = emptyList(),

    val proxyAppListMode: Int = ProxyAppListModeWhitelist,
    val proxyAppListModeBeforeFakeDns: Int = ProxyAppListModeUnset,
    val proxyAppListFakeDnsModeRepaired: Boolean = false,
    val proxyAppListSelectedApps: List<String> = PresetProxyAppPackageNames,
)

val AppState.effectiveLocalDnsEnabled: Boolean
    get() = enableVpnLocalDns

val AppState.rootIpv6DataPathEnabled: Boolean
    get() = enableIpv6 || (effectiveLocalDnsEnabled && !enableRootIpv6Disabler)

val AppState.effectiveFakeDnsEnabled: Boolean
    get() = effectiveLocalDnsEnabled && enableFakeDns

val AppState.requiresGlobalProxyAppMode: Boolean
    get() = runMode.isRootRunMode() && effectiveFakeDnsEnabled &&
        !(enableAppListEnhancement && runMode.supportsAppListEnhancement())

internal fun AppState.withCompatibleProxyAppListMode(): AppState {
    val pool = fakeDnsIpv4Pool.withoutIpv6FakeIpPool()
    val state = if (pool == fakeDnsIpv4Pool) this else copy(fakeDnsIpv4Pool = pool)
    if (state.requiresGlobalProxyAppMode) {
        if (state.proxyAppListMode == ProxyAppListModeGlobal) return state
        return state.copy(
            proxyAppListModeBeforeFakeDns = state.proxyAppListMode,
            proxyAppListMode = ProxyAppListModeGlobal,
        )
    }
    val remembered = state.proxyAppListModeBeforeFakeDns
    if (remembered == ProxyAppListModeBlacklist || remembered == ProxyAppListModeWhitelist) {
        return state.copy(
            proxyAppListMode = remembered,
            proxyAppListModeBeforeFakeDns = ProxyAppListModeUnset,
            proxyAppListFakeDnsModeRepaired = true,
        )
    }
    if (!state.proxyAppListFakeDnsModeRepaired && state.proxyAppListMode == ProxyAppListModeGlobal) {
        return state.copy(
            proxyAppListMode = ProxyAppListModeWhitelist,
            proxyAppListFakeDnsModeRepaired = true,
        )
    }
    if (!state.proxyAppListFakeDnsModeRepaired) {
        return state.copy(proxyAppListFakeDnsModeRepaired = true)
    }
    return state
}

internal fun isValidConnectionTestUrl(url: String): Boolean {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
    return uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
}

internal fun AppState.withNormalizedConnectionTestSettings(): AppState = copy(
    connectionTestUrl = connectionTestUrl.trim().takeIf(::isValidConnectionTestUrl) ?: DefaultConnectionTestUrl,
    connectionTestConcurrent = connectionTestConcurrent.coerceIn(ConnectionTestConcurrentRange),
)
