package com.example.ecolink.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.link.Part
import com.example.ecolink.link.isOn
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.pageWidth

/** What this device takes part in. */
@Composable
fun PartsScreen(onClose: () -> Unit, model: SettingsViewModel = hiltViewModel()) {
    val values by model.settings.values.collectAsStateWithLifecycle()
    PartsContent(values.off, onClose) { part, on ->
        model.settings.update { it.copy(off = if (on) it.off - part else it.off + part) }
    }
}

@Composable
internal fun PartsContent(off: Set<Part>, onClose: () -> Unit, onChange: (Part, Boolean) -> Unit) {
    Scaffold(topBar = { BackBar(stringResource(R.string.parts_title), onClose) }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).pageWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
        ) {
            Text(
                stringResource(R.string.parts_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
            )
            Group {
                for (part in Part.entries) {
                    val isOn = part.isOn(off)
                    // Off because of another part: its own switch would change nothing.
                    val canChange = isOn || part in off
                    Item(
                        stringResource(part.title), icon = part.icon,
                        text = stringResource(if (canChange) part.text else R.string.part_needs_files),
                        trailing = { Switch(checked = isOn, onCheckedChange = null, enabled = canChange) },
                        modifier = Modifier.toggleable(
                            value = isOn, enabled = canChange, role = Role.Switch, onValueChange = { onChange(part, it) },
                        ),
                    )
                }
            }
        }
    }
}
