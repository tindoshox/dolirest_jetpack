package za.co.smbi.dolirest

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdate(
    val version: String,
    val name: String,
    val notes: String,
    val downloadUrl: String,
)

data class DownloadedUpdate(val update: AppUpdate, val apk: File)

internal object UpdateManager {
    private const val latestReleaseUrl =
        "https://api.github.com/repos/tindoshox/dolirest_jetpack/releases/latest"
    private const val userAgent = "Dolirest-Android"

    suspend fun checkForUpdate(): AppUpdate? = withContext(Dispatchers.IO) {
        val connection = (URL(latestReleaseUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", userAgent)
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
            val release = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val version = release.optString("tag_name").removePrefix("v").trim()
            val apk = release.optJSONArray("assets")?.let { assets ->
                (0 until assets.length())
                    .mapNotNull { assets.optJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
            } ?: return@withContext null
            if (version.isBlank() || compareVersions(version, BuildConfig.VERSION_NAME) <= 0) return@withContext null
            AppUpdate(
                version = version,
                name = release.optString("name").ifBlank { "Dolirest $version" },
                notes = release.optString("body").trim(),
                downloadUrl = apk.optString("browser_download_url").takeIf { it.isNotBlank() }
                    ?: return@withContext null,
            )
        } finally {
            connection.disconnect()
        }
    }

    suspend fun download(context: Context, update: AppUpdate): File {
        val apk = withContext(Dispatchers.IO) {
            val target = File(context.cacheDir, "dolirest-${update.version}.apk")
            val connection = (URL(update.downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 60_000
                setRequestProperty("Accept", "application/octet-stream")
                setRequestProperty("User-Agent", userAgent)
            }
            try {
                check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                    "GitHub returned HTTP ${connection.responseCode} while downloading the update."
                }
                connection.inputStream.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                target
            } finally {
                connection.disconnect()
            }
        }
        return apk
    }

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }

    fun canInstallPackages(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        context.startActivity(
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    internal fun compareVersions(first: String, second: String): Int {
        val a = first.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        val b = second.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        return (0 until maxOf(a.size, b.size)).firstNotNullOfOrNull { index ->
            (a.getOrElse(index) { 0 } - b.getOrElse(index) { 0 }).takeIf { it != 0 }
        } ?: 0
    }
}
