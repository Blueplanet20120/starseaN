// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package features.proxy.server.usecase

import app.AppState
import app.ProxyServerState
import features.logs.AndroidAppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import engine.proxy.latency.AndroidProxyLatencyTester
import engine.proxy.latency.ProxyServerLatencyTestMode
import engine.proxy.latency.ProxyServerLatencyTestResult
import features.proxy.server.model.StrategyGroup
import features.proxy.server.model.strategyGroupMembers
import engine.proxy.AndroidProxyEngine
import engine.proxy.ProxyEngineStartRequest
import data.AndroidAppStateStore
import ui.feedback.AndroidToastTipNotifier
import ui.text.formatTemplate
import kotlin.coroutines.cancellation.CancellationException

private const val TcpLatencyTestConcurrency = 16

internal fun restartProxyServiceAfterSelection(
    serverId: Int,
    scope: CoroutineScope,
    serviceRestartMutex: Mutex,
    stateStore: AndroidAppStateStore,
    proxyEngine: AndroidProxyEngine,
    updateAppState: ((AppState) -> AppState) -> Unit,
) {
    scope.launch {
        serviceRestartMutex.withLock {
            val stateSnapshot = stateStore.state.value
            if (stateSnapshot.selectedProxyServerId != serverId) {
                return@withLock
            }
            val status = try {
                proxyEngine.status(stateSnapshot.runMode, stateSnapshot)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                return@withLock
            }
            if (!status.running) return@withLock

            val server = stateSnapshot.proxyServers.firstOrNull { it.id == serverId } ?: return@withLock
            try {
                val restartedStatus = proxyEngine.restart(
                    ProxyEngineStartRequest(
                        appState = stateSnapshot,
                        selectedServer = server,
                    ),
                )
                updateAppState { state ->
                    if (state.selectedProxyServerId == serverId) {
                        state.copy(
                            proxyRunning = restartedStatus.running,
                            localProxyPort = restartedStatus.appState?.localProxyPort ?: state.localProxyPort,
                        )
                    } else {
                        state
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                updateAppState { state ->
                    if (state.selectedProxyServerId == serverId) {
                        state.copy(proxyRunning = false)
                    } else {
                        state
                    }
                }
            }
        }
    }
}

internal fun runProxyServerLatencyTest(
    targetServers: List<ProxyServerState>,
    mode: ProxyServerLatencyTestMode,
    doneTemplate: String,
    showSingleResult: Boolean,
    scope: CoroutineScope,
    stateStore: AndroidAppStateStore,
    updateAppState: ((AppState) -> AppState) -> Unit,
    proxyLatencyTester: AndroidProxyLatencyTester,
    tipNotifier: AndroidToastTipNotifier,
    noTestableServersMessage: String,
    latencyResultTemplate: String,
    latencyFailedMessage: String,
) {
    if (targetServers.isEmpty()) {
        scope.launch {
            tipNotifier.show(noTestableServersMessage)
        }
        return
    }

    scope.launch {
        val stateSnapshot = stateStore.state.value
        val targetIds = targetServers.map { server -> server.id }.toSet()
        // A strategy group has no single outbound to measure: test its members and report the best one.
        val groupMembers = targetServers.mapNotNull { server ->
            (server.server as? StrategyGroup)?.let { group -> server.id to stateSnapshot.strategyGroupMembers(group) }
        }.toMap()
        val testedServers = (targetServers.filter { server -> server.id !in groupMembers } + groupMembers.values.flatten())
            .distinctBy(ProxyServerState::id)
        val clearedIds = targetIds + testedServers.map(ProxyServerState::id)
        updateAppState { state ->
            state.copy(
                proxyServers = state.proxyServers.map { server ->
                    if (server.id in clearedIds) server.copy(latency = "") else server
                },
            )
        }

        val concurrency = when (mode) {
            ProxyServerLatencyTestMode.TcpConnect -> TcpLatencyTestConcurrency
            ProxyServerLatencyTestMode.RealConnection -> stateSnapshot.connectionTestConcurrent
        }
        val semaphore = Semaphore(concurrency)

        supervisorScope {
            val results = testedServers.associate { server ->
                server.id to async {
                    semaphore.withPermit {
                        runCatching {
                            proxyLatencyTester.test(
                                appState = stateSnapshot,
                                server = server,
                                mode = mode,
                            )
                        }.getOrElse {
                            ProxyServerLatencyTestResult.Failed
                        }
                    }
                }
            }
            val reportedServers = (testedServers + targetServers).distinctBy(ProxyServerState::id)
            val outcomes = reportedServers.map { server ->
                async {
                    val result = groupMembers[server.id]
                        ?.map { member -> results.getValue(member.id).await() }
                        ?.bestStrategyGroupLatencyResult()
                        ?: results.getValue(server.id).await()
                    val latency = result.toLatencyText(latencyFailedMessage)
                    updateAppState { state ->
                        state.copy(
                            proxyServers = state.proxyServers.map {
                                if (it.id == server.id) it.copy(latency = latency) else it
                            },
                        )
                    }
                    if (showSingleResult && server.id in targetIds) {
                        tipNotifier.show(
                            latencyResultTemplate.formatTemplate(
                                "name" to server.server.getInfo().remarks,
                                "latency" to latency,
                            ),
                        )
                    }
                    // A group and its members may all receive results. Count only requested targets.
                    result.takeIf { server.id in targetIds }
                }
            }.awaitAll().filterNotNull()
            val failed = outcomes.count { it.elapsedMillis < 0 }
            if (failed > 0) {
                AndroidAppLogger.warn(
                    "ProxyLatencyTest",
                    "Latency test completed | mode=$mode | total=${outcomes.size} | failed=$failed",
                )
            } else {
                AndroidAppLogger.debug("ProxyLatencyTest") {
                    "Latency test completed | mode=$mode | total=${outcomes.size}"
                }
            }
        }

        if (!showSingleResult) {
            tipNotifier.show(doneTemplate.formatTemplate("count" to targetServers.size))
        }
    }
}

private fun List<ProxyServerLatencyTestResult>.bestStrategyGroupLatencyResult(): ProxyServerLatencyTestResult {
    return filter { result -> result.elapsedMillis >= 0 }
        .minByOrNull(ProxyServerLatencyTestResult::elapsedMillis)
        ?: ProxyServerLatencyTestResult.Failed
}

private fun ProxyServerLatencyTestResult.toLatencyText(failedMessage: String): String {
    return if (elapsedMillis >= 0) "$elapsedMillis ms" else failedMessage
}
