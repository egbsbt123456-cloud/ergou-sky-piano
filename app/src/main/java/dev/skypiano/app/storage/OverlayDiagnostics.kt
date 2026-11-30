package dev.skypiano.app.storage

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.IOException
import java.time.Instant

/** A bounded, app-private trace of overlay diagnostics. Export requires an explicit file destination. */
internal object OverlayDiagnostics {
    val gamePackages = setOf(
        "com.tgc.sky.android", "com.netease.sky", "com.netease.sky.mi",
        "com.netease.sky.vivo", "com.netease.sky.nearme.gamecenter", "com.tencent.tmgp.eyou.eygy",
        "com.netease.sky.huawei", "com.netease.sky.bilibili", "com.netease.sky.m4399", "com.netease.sky.aligames"
    )
    private const val MAX_EVENTS = 120
    private const val EVENTS_KEY = "events"
    private fun preferences(context: Context) =
        context.getSharedPreferences("overlay_diagnostics", Context.MODE_PRIVATE)

    @Synchronized
    fun record(context: Context, event: String) {
        val preferences = preferences(context)
        val previous = preferences.getString(EVENTS_KEY, "").orEmpty()
        val line = "${Instant.now()} $event"
        val events = (previous.lineSequence().filter { it.isNotBlank() }.toList() + line)
            .takeLast(MAX_EVENTS).joinToString("\n")
        preferences.edit().putString(EVENTS_KEY, events).apply()
    }

    @Suppress("DEPRECATION")
    fun export(context: Context, destination: Uri, touchServiceConnected: Boolean) {
        val packageManager = context.packageManager
        val appVersion = packageManager.getPackageInfo(context.packageName, 0).versionName
        val installedGames = gamePackages.mapNotNull { pkg ->
            try {
                val info = packageManager.getPackageInfo(pkg, 0)
                "$pkg version=${info.versionName} code=${if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode}"
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }
        val report = buildString {
            appendLine("SkyPiano overlay diagnostics")
            appendLine("appVersion=$appVersion exportedAt=${Instant.now()}")
            appendLine("device=${Build.MANUFACTURER} ${Build.MODEL} Android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}")
            appendLine("overlayPermission=${Settings.canDrawOverlays(context)} touchServiceConnected=$touchServiceConnected")
            installedGames.forEach { appendLine("game=$it") }
            if (installedGames.isEmpty()) appendLine("game=none of the supported packages visible")
            appendLine()
            appendLine(preferences(context).getString(EVENTS_KEY, "").orEmpty().ifBlank { "(no events)" })
        }
        val output = context.contentResolver.openOutputStream(destination, "wt")
            ?: throw IOException("Couldn't open diagnostics destination")
        output.bufferedWriter(Charsets.UTF_8).use { it.write(report) }
    }
}
