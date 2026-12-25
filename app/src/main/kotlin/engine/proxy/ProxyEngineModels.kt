// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package engine.proxy

import android.content.Context
import app.AppState
import app.ProxyServerState
import engine.root.runtime.model.RootRuntimeOwner
import engine.root.runtime.model.RootRuntimeSnapshot
import engine.stats.ProxyTrafficStatsRuntime
import engine.stats.ProxyTrafficStatsRuntimeStore
import engine.stats.XrayStatsApiListenAddress
import engine.stats.resolveXrayStatsApiPort
import engine.stats.xrayStatsApiExcludedPorts
import engine.xray.XrayStatsApiConfig
import engine.xray.XrayStatsApiTag
import engine.xray.customXrayConfig
import engine.xray.objectValue
import engine.xray.stringValue

data class ProxyEngineStartRequest(
    val appState: AppState,
    val selectedServer: ProxyServerState,
    val xrayStatsApiListenAddress: String? = null,
    val xrayStatsApiPort: Int? = null,
) {
    internal val customConfig by lazy { selectedServer.customXrayConfig() }
}

data class ProxyEngineStatus(
    val running: Boolean,
    val runMode: Int? = null,
    val appState: AppState? = null,
    val rootSnapshot: RootRuntimeSnapshot? = null,
    val heldByServiceControl: Boolean = false,
) {
    companion object {
        fun fromRootSnapshot(
            localOwner: RootRuntimeOwner,
            runMode: Int,
            snapshot: RootRuntimeSnapshot,
        ): ProxyEngineStatus = ProxyEngineStatus(
            running = snapshot.owner == localOwner && snapshot.running,
            runMode = runMode,
            rootSnapshot = snapshot,
        )
    }
}

internal fun ProxyEngineStartRequest.xrayStatsApiConfig(): XrayStatsApiConfig? {
    val listenAddress = xrayStatsApiListenAddress?.takeIf(String::isNotBlank) ?: return null
    val port = xrayStatsApiPort?.takeIf { value -> value > 0 } ?: return null
    return XrayStatsApiConfig(
        listenAddress = listenAddress,
        port = port,
        apiTag = customConfig?.json?.objectValue("api")?.stringValue("tag") ?: XrayStatsApiTag,
    )
}

/**
 * Adds the stats API inbound to a configuration that is about to be published. The port is
 * persisted as soon as it is allocated, so the running core and the ROOT boot script always
 * share it; see [resolveXrayStatsApiPort] for when [verifyAvailability] must be off.
 */
internal fun ProxyEngineStartRequest.withTrafficStatsConfig(
    context: Context,
    verifyAvailability: Boolean,
): Pair<ProxyEngineStartRequest, ProxyTrafficStatsRuntime?> {
    if (!appState.enableTrafficStatsNotification) {
        return this to null
    }
    val storedPort = ProxyTrafficStatsRuntimeStore.readPort(context)
    val port = resolveXrayStatsApiPort(
        preferredPort = storedPort,
        excludedPorts = appState.xrayStatsApiExcludedPorts(),
        verifyAvailability = verifyAvailability,
    )
    if (port != storedPort) {
        ProxyTrafficStatsRuntimeStore.writePort(context, port)
    }
    val request = copy(
        xrayStatsApiListenAddress = XrayStatsApiListenAddress,
        xrayStatsApiPort = port,
    )
    val statsApiConfig = checkNotNull(request.xrayStatsApiConfig())
    val runtime = ProxyTrafficStatsRuntime(
        listenAddress = statsApiConfig.listenAddress,
        port = statsApiConfig.port,
        serverName = selectedServer.trafficStatsServerName(),
        apiTag = statsApiConfig.apiTag,
    )
    return request to runtime
}

private fun ProxyServerState.trafficStatsServerName(): String {
    val info = server.getInfo()
    return info.remarks.ifBlank { info.protocol }
}
