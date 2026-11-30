package dev.skypiano.app.ui.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.skypiano.app.R

private enum class SettingsBlock(
    val title: String,
    val detail: String,
    @DrawableRes val icon: Int,
    val ink: Color,
    val fill: Color,
    val accent: Color
) {
    CALIBRATION("琴键校准", "配置光遇琴键的位置", R.drawable.ic_settings_calibration,
        Color(0xFF24558F), Color(0xFFECF4FF), Color(0xFFC9DFFB)),
    PERMISSIONS("权限", "光遇内弹奏需要这两项权限", R.drawable.ic_settings_permissions,
        Color(0xFF674496), Color(0xFFF5EEFD), Color(0xFFE3D4F6)),
    TUTORIAL("使用教程", "查看权限、校准和演奏步骤", R.drawable.ic_settings_tutorial,
        Color(0xFF27644F), Color(0xFFEAF8F0), Color(0xFFCCE8D9)),
    DIAGNOSTICS("导出诊断日志", "保存日志文件，便于排查问题", R.drawable.ic_settings_diagnostics,
        Color(0xFF874717), Color(0xFFFFF1E5), Color(0xFFF2D5B9))
}

@Composable
internal fun SettingsHomeScreen(
    versionLabel: String,
    onCalibrate: () -> Unit,
    onAccessibility: () -> Unit,
    onOverlayPermission: () -> Unit,
    onTutorial: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onOpenLicenses: () -> Unit,
    modifier: Modifier = Modifier,
    advancedContent: @Composable () -> Unit
) {
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("设置", style = MaterialTheme.typography.headlineSmall)
        SettingsBlockCard(SettingsBlock.CALIBRATION, onCalibrate)
        SettingsBlockCard(SettingsBlock.PERMISSIONS) {
            HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = SettingsBlock.PERMISSIONS.accent)
            Column(Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = onAccessibility, colors = ButtonDefaults.textButtonColors(
                    contentColor = SettingsBlock.PERMISSIONS.ink
                )) { Text("无障碍服务") }
                TextButton(onClick = onOverlayPermission, colors = ButtonDefaults.textButtonColors(
                    contentColor = SettingsBlock.PERMISSIONS.ink
                )) { Text("悬浮窗权限") }
            }
        }
        SettingsBlockCard(SettingsBlock.TUTORIAL, onTutorial)
        SettingsBlockCard(SettingsBlock.DIAGNOSTICS, onExportDiagnostics)
        HorizontalDivider()
        OutlinedButton(onClick = onOpenLicenses, modifier = Modifier.fillMaxWidth()) {
            Text("音频转谱开源许可")
        }
        OutlinedButton(onClick = { showAdvanced = !showAdvanced }, modifier = Modifier.fillMaxWidth()) {
            Text(if (showAdvanced) "收起高级设置" else "高级设置")
        }
        if (showAdvanced) advancedContent()
        Text(
            versionLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingsBlockCard(
    block: SettingsBlock,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit = {}
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = block.fill, contentColor = block.ink),
        border = BorderStroke(1.dp, block.accent)
    ) {
        val row = Modifier.fillMaxWidth()
        Row(
            modifier = (if (onClick == null) row else row.clickable(role = Role.Button, onClick = onClick))
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.size(46.dp).background(block.accent, RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(painterResource(block.icon), contentDescription = null, modifier = Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(block.title, style = MaterialTheme.typography.titleMedium)
                Text(block.detail, style = MaterialTheme.typography.bodySmall)
            }
            if (onClick != null) {
                Icon(
                    painterResource(R.drawable.ic_library_filter_chevron),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp).rotate(-90f)
                )
            }
        }
        content()
    }
}
