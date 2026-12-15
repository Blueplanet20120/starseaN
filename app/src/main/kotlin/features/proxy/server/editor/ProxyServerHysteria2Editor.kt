// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

package features.proxy.server.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.R
import features.proxy.server.model.Hysteria2
import androidx.compose.ui.res.stringResource
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference


internal fun LazyListScope.hysteria2ProxyServer(hy2Edit: Hysteria2) {
    item(key = "properties") {
        val focusManager = LocalFocusManager.current
        val obfsOptions = remember {
            val types = listOf("none", "salamander", "gecko")
            if (hy2Edit.obfs.isNotEmpty() && hy2Edit.obfs !in types) types + hy2Edit.obfs else types
        }
        val obfs = remember {
            mutableIntStateOf(obfsOptions.indexOf(hy2Edit.obfs).coerceAtLeast(0))
        }
        val selectedObfs = obfsOptions[obfs.intValue]
        SmallTitle(text = stringResource(R.string.proxy_editor_properties))
        TextField(
            label = stringResource(R.string.proxy_editor_remarks),
            state = rememberTextFieldState(initialText = hy2Edit.remarks),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.remarks = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        TextField(
            label = stringResource(R.string.proxy_editor_server),
            state = rememberTextFieldState(initialText = hy2Edit.server),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.server = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        TextField(
            label = stringResource(R.string.proxy_editor_port),
            state = rememberTextFieldState(initialText = hy2Edit.port),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                if (!asCharSequence().isDigitsOnly()) {
                    revertAllChanges()
                    return@InputTransformation
                }
                hy2Edit.port = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        TextField(
            label = stringResource(R.string.proxy_editor_auth),
            state = rememberTextFieldState(initialText = hy2Edit.auth),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.auth = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        OverlayDropdownPreference(
            title = stringResource(R.string.proxy_editor_obfs_type),
            items = obfsOptions,
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            selectedIndex = obfs.intValue,
            onSelectedIndexChange = { index ->
                if (obfs.intValue != index) {
                    obfs.intValue = index
                    hy2Edit.configureObfs(obfsOptions[index])
                }
            },
        )
        AnimatedVisibility(
            visible = selectedObfs != "none",
            enter = fadeIn() + expandVertically(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            TextField(
                label = stringResource(R.string.proxy_editor_obfs_password),
                state = rememberTextFieldState(initialText = hy2Edit.obfsPassword),
                lineLimits = TextFieldLineLimits.SingleLine,
                inputTransformation = InputTransformation {
                    hy2Edit.obfsPassword = asCharSequence().toString()
                },
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
                onKeyboardAction = { focusManager.clearFocus() },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        }
        AnimatedVisibility(
            visible = selectedObfs == "gecko",
            enter = fadeIn() + expandVertically(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column {
                TextField(
                    label = stringResource(R.string.proxy_editor_gecko_min_packet_size),
                    state = rememberTextFieldState(initialText = hy2Edit.minPacketSize),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    inputTransformation = InputTransformation {
                        if (!asCharSequence().isDigitsOnly()) {
                            revertAllChanges()
                            return@InputTransformation
                        }
                        hy2Edit.minPacketSize = asCharSequence().toString()
                    },
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    onKeyboardAction = { focusManager.clearFocus() },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                TextField(
                    label = stringResource(R.string.proxy_editor_gecko_max_packet_size),
                    state = rememberTextFieldState(initialText = hy2Edit.maxPacketSize),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    inputTransformation = InputTransformation {
                        if (!asCharSequence().isDigitsOnly()) {
                            revertAllChanges()
                            return@InputTransformation
                        }
                        hy2Edit.maxPacketSize = asCharSequence().toString()
                    },
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    onKeyboardAction = { focusManager.clearFocus() },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
            }
        }
        TextField(
            label = stringResource(R.string.proxy_editor_mport),
            state = rememberTextFieldState(initialText = hy2Edit.mport),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.mport = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        TextField(
            label = stringResource(R.string.proxy_editor_mport_hop_interval),
            state = rememberTextFieldState(initialText = hy2Edit.mportHopInt),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.mportHopInt = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        TextField(
            label = stringResource(R.string.proxy_editor_down_bandwidth),
            state = rememberTextFieldState(initialText = hy2Edit.down),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.down = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        TextField(
            label = stringResource(R.string.proxy_editor_up_bandwidth),
            state = rememberTextFieldState(initialText = hy2Edit.up),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.up = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
    }
    item(key = "tls") {
        val focusManager = LocalFocusManager.current
        val fingerprintOptions = remember {
            val values = listOf("", "chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized")
            if (hy2Edit.fp in values) values else values + hy2Edit.fp
        }
        val fingerprint = remember {
            mutableIntStateOf(fingerprintOptions.indexOf(hy2Edit.fp).coerceAtLeast(0))
        }
        SmallTitle(text = stringResource(R.string.proxy_editor_tls_settings))
        TextField(
            label = "SNI",
            state = rememberTextFieldState(initialText = hy2Edit.sni),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.sni = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        OverlayDropdownPreference(
            title = stringResource(R.string.proxy_editor_tls_fingerprint),
            items = fingerprintOptions,
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            selectedIndex = fingerprint.intValue,
            onSelectedIndexChange = { index ->
                fingerprint.intValue = index
                hy2Edit.fp = fingerprintOptions[index]
            },
        )
        TextField(
            label = "ALPN",
            state = rememberTextFieldState(initialText = hy2Edit.alpn),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.alpn = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        TextField(
            label = "EchConfigList",
            state = rememberTextFieldState(initialText = hy2Edit.ech),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.ech = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        TextField(
            label = stringResource(R.string.proxy_editor_certificate_fingerprint),
            state = rememberTextFieldState(initialText = hy2Edit.pinSHA256),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.pinSHA256 = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        TextField(
            label = "VerifyPeerCertByName",
            state = rememberTextFieldState(initialText = hy2Edit.vcn),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation {
                hy2Edit.vcn = asCharSequence().toString()
            },
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            onKeyboardAction = { focusManager.clearFocus() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
    }
}
