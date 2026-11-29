// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings.sheets

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.ConnectionTestConcurrentRange
import app.R
import app.isValidConnectionTestUrl
import engine.xray.LeastLoadMinIntervalSeconds
import engine.xray.ObservatoryHttpMethods
import engine.xray.ObservatorySamplingRange
import engine.xray.XrayObservatorySettings
import engine.xray.isValidLeastLoadInterval
import engine.xray.isValidObservatoryDuration
import features.settings.ProbeSettingsDraft
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.window.WindowBottomSheet
import utils.toIntInRangeOrNull

@Composable
internal fun ProbeSettingsBottomSheet(
    show: Boolean,
    draft: ProbeSettingsDraft,
    onDraftChange: (ProbeSettingsDraft) -> Unit,
    onDismissRequest: () -> Unit,
    onSave: (String, Int, XrayObservatorySettings) -> Unit,
) {
    val observatory = draft.observatory
    val concurrent = draft.concurrent.toIntInRangeOrNull(ConnectionTestConcurrentRange)
    val sampling = draft.sampling.toIntInRangeOrNull(ObservatorySamplingRange)
    val leastPingIntervalValid = isValidObservatoryDuration(observatory.leastPingInterval)
    val leastLoadIntervalValid = sampling != null && isValidLeastLoadInterval(observatory.leastLoadInterval, sampling)
    val timeoutValid = isValidObservatoryDuration(observatory.leastLoadTimeout)
    val urlValid = isValidConnectionTestUrl(draft.url)
    val canSave = urlValid && concurrent != null && sampling != null &&
        leastPingIntervalValid && leastLoadIntervalValid && timeoutValid
    WindowBottomSheet(
        show = show,
        title = stringResource(R.string.settings_probe),
        startAction = {
            TextButton(text = stringResource(R.string.common_cancel), onClick = onDismissRequest)
        },
        endAction = {
            TextButton(
                text = stringResource(R.string.settings_save_and_apply),
                enabled = canSave,
                onClick = {
                    if (concurrent != null && sampling != null) {
                        onSave(draft.url, concurrent, observatory.copy(leastLoadSampling = sampling).normalized())
                    }
                },
            )
        },
        onDismissRequest = onDismissRequest,
    ) {
        SettingsSheetContent {
            SmallTitle(
                text = stringResource(R.string.settings_connection_test),
                modifier = Modifier.padding(bottom = 8.dp),
            )
            SettingsTextField(
                value = draft.url,
                onValueChange = { onDraftChange(draft.copy(url = it)) },
                label = stringResource(R.string.settings_connection_test_url),
                errorText = if (urlValid) null else stringResource(R.string.settings_connection_test_url_invalid),
            )
            SettingsTextField(
                value = draft.concurrent,
                onValueChange = { onDraftChange(draft.copy(concurrent = it)) },
                label = stringResource(R.string.settings_connection_test_concurrent),
                errorText = if (concurrent != null) {
                    null
                } else {
                    stringResource(
                        R.string.settings_connection_test_concurrent_invalid,
                        ConnectionTestConcurrentRange.first,
                        ConnectionTestConcurrentRange.last,
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            )
            SmallTitle(
                text = stringResource(R.string.settings_observatory),
                modifier = Modifier.padding(bottom = 8.dp),
            )
            SettingsTextField(
                value = observatory.leastPingInterval,
                onValueChange = { onDraftChange(draft.copy(observatory = observatory.copy(leastPingInterval = it))) },
                label = stringResource(R.string.settings_observatory_least_ping_interval),
                errorText = if (leastPingIntervalValid) null else stringResource(R.string.settings_observatory_duration_invalid),
            )
            SettingsTextField(
                value = observatory.leastLoadInterval,
                onValueChange = { onDraftChange(draft.copy(observatory = observatory.copy(leastLoadInterval = it))) },
                label = stringResource(R.string.settings_observatory_least_load_interval),
                errorText = if (leastLoadIntervalValid) {
                    null
                } else {
                    stringResource(
                        R.string.settings_observatory_least_load_interval_invalid,
                        LeastLoadMinIntervalSeconds,
                    )
                },
            )
            WindowDropdownPreference(
                title = stringResource(R.string.settings_observatory_least_load_method),
                items = ObservatoryHttpMethods,
                selectedIndex = ObservatoryHttpMethods.indexOf(observatory.leastLoadMethod).coerceAtLeast(0),
                onSelectedIndexChange = {
                    onDraftChange(draft.copy(observatory = observatory.copy(leastLoadMethod = ObservatoryHttpMethods[it])))
                },
            )
            SettingsTextField(
                value = draft.sampling,
                onValueChange = { onDraftChange(draft.copy(sampling = it)) },
                label = stringResource(R.string.settings_observatory_least_load_sampling),
                errorText = if (sampling != null) {
                    null
                } else {
                    stringResource(
                        R.string.settings_observatory_sampling_invalid,
                        ObservatorySamplingRange.first,
                        ObservatorySamplingRange.last,
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            )
            SettingsTextField(
                value = observatory.leastLoadTimeout,
                onValueChange = { onDraftChange(draft.copy(observatory = observatory.copy(leastLoadTimeout = it))) },
                label = stringResource(R.string.settings_observatory_least_load_timeout),
                errorText = if (timeoutValid) null else stringResource(R.string.settings_observatory_duration_invalid),
            )
        }
    }
}
