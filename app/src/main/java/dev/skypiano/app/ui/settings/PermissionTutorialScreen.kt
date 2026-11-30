package dev.skypiano.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PermissionTutorialScreen(onBack: () -> Unit) {
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("使用教程") },
            navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }
        )
    }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            TutorialSection("开启演奏权限", "在设置页打开「权限」，开启「演奏触控」无障碍服务和本应用的悬浮窗权限。")
            TutorialSection("校准光遇琴键", "打开弹琴页的悬浮窗，进入光遇并打开乐器。展开悬浮窗点「校准」，把 15 个圆点对准对应琴键，再点「保存退出」。")
            TutorialSection("选择曲目并演奏", "在曲库或悬浮窗里选择琴谱，回到乐器界面后点击悬浮窗的开始按钮。需要从中间开始，可以先调整演奏起点。")
        }
    }
}

@Composable
private fun TutorialSection(title: String, instruction: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(instruction, style = MaterialTheme.typography.bodyMedium)
    }
}
