package dev.skypiano.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AudioLicensesDialog(onClose: () -> Unit) {
    val assets = LocalContext.current.assets
    var license by remember { mutableStateOf("正在读取…") }
    LaunchedEffect(assets) {
        license = withContext(Dispatchers.IO) {
            listOf("NOTICE", "LICENSE", "LiteRT-LICENSE").joinToString("\n\n") { name ->
                assets.open("basic-pitch/$name.txt").bufferedReader().use { it.readText() }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("音频转谱开源许可") },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(license, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } }
    )
}
