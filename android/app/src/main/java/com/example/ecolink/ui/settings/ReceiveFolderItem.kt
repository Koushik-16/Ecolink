package com.example.ecolink.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.ecolink.R
import com.example.ecolink.files.ReceiveFolder
import com.example.ecolink.ui.Item

/** Shows where received files are saved, and lets the user choose another folder. */
@Composable
internal fun ReceiveFolderItem(folder: ReceiveFolder) {
    var name by remember { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(folder) {
        name = folder.name()
        onPauseOrDispose {}
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) folder.choose(tree)
        name = folder.name()
    }
    ReceiveFolderItem(name, onChange = { pick.launch(null) }) {
        folder.reset()
        name = null
    }
}

@Composable
internal fun ReceiveFolderItem(name: String?, onChange: () -> Unit, onReset: () -> Unit) {
    Item(
        stringResource(R.string.receive_title), text = name ?: stringResource(R.string.receive_default),
        icon = R.drawable.ic_download, onClick = onChange, isTrailingWide = true,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (name != null) {
                    IconButton(onClick = onReset) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.receive_reset))
                    }
                }
                TextButton(onClick = onChange) { Text(stringResource(R.string.receive_change)) }
            }
        },
    )
}
