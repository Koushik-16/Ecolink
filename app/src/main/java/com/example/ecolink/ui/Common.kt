package com.example.ecolink.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.DeviceKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = { Text(title) },
        actions = actions,
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
            }
        },
    )
}

/** Explains an empty list or how to use a full one. */
@Composable
fun Hint(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}

@get:DrawableRes
val DeviceKind.icon: Int
    get() = when (this) {
        DeviceKind.PHONE -> R.drawable.ic_phone
        DeviceKind.TABLET -> R.drawable.ic_tablet
        DeviceKind.PC -> R.drawable.ic_pc
    }

/** What the user can do about a failed pairing. */
@get:StringRes
val CoreException.explanation: Int
    get() = when (this) {
        is CoreException.InvalidCode -> R.string.error_invalid
        is CoreException.UnsupportedVersion -> R.string.error_version
        is CoreException.OwnCode -> R.string.error_own
        is CoreException.Unreachable -> R.string.error_unreachable
        is CoreException.CodeExpired -> R.string.error_expired
        is CoreException.Rejected -> R.string.error_rejected
        is CoreException.NoNetwork -> R.string.error_network
        is CoreException.SecondPc -> R.string.error_second_pc
        else -> R.string.error_other
    }
