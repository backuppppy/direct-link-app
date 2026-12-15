package com.directlink.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A newer version published as a GitHub release of [BuildConfig.UPDATE_REPO]. */
data class AppRelease(val version: String, val apkUrl: String, val sizeBytes: Long)

sealed class UpdateCheck {
    data class Available(val release: AppRelease) : UpdateCheck()
    object UpToDate : UpdateCheck()
    data class Failed(val message: String) : UpdateCheck()
}

object AppUpdater {

    private const val API = "https://api.github.com/repos/"

    /** Network call: run off the main thread. */
    fun check(currentVersion: String = BuildConfig.VERSION_NAME): UpdateCheck {
        val conn = (URL(API + BuildConfig.UPDATE_REPO + "/releases/latest").openConnection() as HttpURLConnection).apply {
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 15_000
            readTimeout = 15_000
        }
        return try {
            when (val code = conn.responseCode) {
                200 -> {
                    val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    val version = json.optString("tag_name").removePrefix("v")
                    val assets = json.optJSONArray("assets")
                    var apk: AppRelease? = null
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.getJSONObject(i)
                            if (a.optString("name").endsWith(".apk")) {
                                apk = AppRelease(version, a.optString("browser_download_url"), a.optLong("size"))
                                break
                            }
                        }
                    }
                    when {
                        apk == null -> UpdateCheck.Failed("בגרסה האחרונה אין קובץ APK")
                        isNewer(version, currentVersion) -> UpdateCheck.Available(apk)
                        else -> UpdateCheck.UpToDate
                    }
                }
                404 -> UpdateCheck.Failed("לא נמצאו גרסאות. ייתכן שהמאגר ${BuildConfig.UPDATE_REPO} פרטי")
                else -> UpdateCheck.Failed("GitHub החזיר שגיאה $code")
            }
        } catch (e: IOException) {
            UpdateCheck.Failed("אין חיבור ל-GitHub: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    /** Compares versions like 0.1.12 and 0.1.9 number by number. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Downloads the APK into the app's cache. Network call: run off the main thread. */
    fun download(context: Context, release: AppRelease, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "direct-link-${release.version}.apk")
        var url = URL(release.apkUrl)
        // GitHub answers with a redirect to its file storage; follow it by hand (https only).
        repeat(5) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val next = URL(url, conn.getHeaderField("Location"))
                    if (next.protocol != "https") throw IOException("כתובת הורדה לא מאובטחת")
                    url = next
                    return@repeat
                }
                if (code != 200) throw IOException("ההורדה נכשלה ($code)")
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var last = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val p = (done * 100 / total).toInt()
                                if (p != last) { last = p; onProgress(p) }
                            }
                        }
                    }
                }
                return file
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("יותר מדי הפניות בהורדה")
    }

    /** Hands the APK to Android's installer, which asks the user to confirm. */
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("app.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val intent = Intent(context, UpdateInstallReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pending.intentSender)
        }
    }
}
