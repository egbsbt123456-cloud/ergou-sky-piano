package dev.skypiano.app

import android.content.Intent
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import dev.skypiano.app.debug.TouchTestActivity

@Composable
internal fun DebugTouchTestEntry() {
    val context = LocalContext.current
    Button(onClick = { context.startActivity(Intent(context, TouchTestActivity::class.java)) }) {
        Text("进入15键触控测试")
    }
}
