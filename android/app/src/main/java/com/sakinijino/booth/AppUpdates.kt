package com.sakinijino.booth

import android.app.Application
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal fun checkDue(now: Long, last: Long) = last == 0L || now < last || now - last >= TimeUnit.DAYS.toMillis(1)

// Shared across activity recreation. Only network and APK verification run off the main thread.
internal class AppUpdates(private val app: Application) {
    @Suppress("DEPRECATION")
    private val installed = app.packageManager.getPackageInfo(app.packageName, 0)
    val current: String = installed.versionName.orEmpty()
    private val prefs = app.getSharedPreferences("updates", 0)
    private val observers = mutableSetOf<() -> Unit>()
    val automatic get() = prefs.getBoolean("automatic", false)
    var release = runCatching {
        AndroidRelease(prefs.getString("version", "").orEmpty(), prefs.getLong("size", 0),
            prefs.getString("digest", "").orEmpty())
    }.getOrNull()?.takeIf { it.code > installed.longVersionCode }
        private set
    var busy = false
        private set
    var progress: Int? = null
        private set
    var error: String? = null
        private set
    var apk: File? = null
        private set
    val lastSuccess get() = prefs.getLong("success", 0L)

    init {
        // A verified file is only reusable in this process. Remove leftovers after install or exit.
        File(app.cacheDir, "updates").listFiles()?.forEach { it.delete() }
    }

    fun listen(observer: () -> Unit): () -> Unit {
        observers.add(observer)
        observer()
        return { observers.remove(observer) }
    }

    private fun publish() = observers.toList().forEach { it() }

    fun setAutomatic(enabled: Boolean) {
        prefs.edit().putBoolean("automatic", enabled).apply()
        checkIfDue()
    }

    fun checkIfDue() {
        if (automatic && checkDue(System.currentTimeMillis(), prefs.getLong("attempt", 0))) checkNow()
    }

    fun checkNow() {
        if (busy) return
        prefs.edit().putLong("attempt", System.currentTimeMillis()).apply()
        runTask("检查失败，请检查网络后重试，或在浏览器中下载。", GitHubReleases::latest) { latest ->
            val update = latest.takeIf { it.code > installed.longVersionCode }
            if (release != update) {
                apk?.delete()
                apk = null
            }
            release = update
            prefs.edit().putLong("success", System.currentTimeMillis())
                .putString("version", latest.version).putLong("size", latest.size)
                .putString("digest", latest.digest).apply()
        }
    }

    fun download() {
        val update = release ?: return
        if (busy) return
        progress = 0
        runTask("下载失败，请检查网络和可用空间后重试。", {
            GitHubReleases.download(app, update) { percent ->
                app.mainExecutor.execute {
                    progress = percent
                    publish()
                }
            }
        }) { apk = it }
    }

    private fun <T> runTask(failure: String, task: () -> T, success: (T) -> Unit) {
        busy = true
        error = null
        publish()
        thread(name = "Booth update") {
            val result = runCatching(task)
            app.mainExecutor.execute {
                busy = false
                result.onSuccess(success).onFailure {
                    error = if (it is IllegalArgumentException && progress != null) {
                        "安装包校验失败。请使用与当前版本签名一致的 Booth 安装包。"
                    } else failure
                }
                progress = null
                publish()
            }
        }
    }
}
