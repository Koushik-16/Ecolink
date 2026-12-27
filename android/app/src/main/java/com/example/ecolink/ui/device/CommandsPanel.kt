package com.example.ecolink.ui.device

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.example.ecolink.R
import com.example.ecolink.core.CommandInfo
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.Hint
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.SectionTitle

/** What can be started on the PC. */
@Composable
internal fun CommandsPanel(commands: List<CommandInfo>, onRun: (CommandInfo) -> Unit) {
    var asking by remember { mutableStateOf<CommandInfo?>(null) }
    SectionTitle(R.string.commands_title)
    if (commands.isEmpty()) return Hint(R.string.commands_none)
    Group {
        for (command in commands) {
            Item(command.name, icon = command.icon, onClick = { if (command.confirm) asking = command else onRun(command) })
        }
    }
    asking?.let { command ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(R.string.commands_confirm, command.name)) },
            confirmButton = {
                TextButton(onClick = {
                    asking = null
                    onRun(command)
                }) { Text(stringResource(R.string.commands_run)) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private val CommandInfo.icon: Int
    get() = when (kind) {
        "lock" -> R.drawable.ic_lock
        "sleep", "hibernate" -> R.drawable.ic_moon
        "restart" -> R.drawable.ic_sync
        "shut_down" -> R.drawable.ic_power
        "link" -> R.drawable.ic_link
        else -> R.drawable.ic_terminal
    }
