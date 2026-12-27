package com.sakinijino.booth

import android.content.Context
import android.content.pm.PackageManager
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private const val REPO = "sakinijino/booth"
private const val APK = "Booth-Android.apk"
private const val API = "https://api.github.com/repos/$REPO/releases/latest"
internal const val RELEASES = "https://github.com/$REPO/releases"
private val stable = Regex("""([1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})""")

// Match the stable tag and versionCode rules in release.yml.
internal data class AndroidRelease(val version: String, val size: Long, val digest: String) {
    val code: Long
    init {
        val (major, minor, patch) = requireNotNull(stable.matchEntire(version)).destructured
        code = major.toLong() * 1_000_000 + minor.toLong() * 1000 + patch.toLong()
        require(code <= 2_100_000_000 && size in 1..100_000_000L)
        require(digest.matches(Regex("sha256:[0-9a-f]{64}")))
    }

    companion object {
        fun parse(json: JSONObject): AndroidRelease {
            require(!json.getBoolean("draft") && !json.getBoolean("prerelease"))
            val tag = json.getString("tag_name")
            require(tag.startsWith("v"))
            val assets = json.getJSONArray("assets")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .single { it.getString("name") == APK }
            require(apk.getString("state") == "uploaded")
            return AndroidRelease(tag.drop(1), apk.getLong("size"), apk.getString("digest"))
        }
    }

    fun copyVerified(input: InputStream, output: OutputStream, progress: (Int) -> Unit) {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        var percent = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= size)
            sha.update(buffer, 0, count)
            output.write(buffer, 0, count)
            val next = (100 * total / size).toInt()
            if (next != percent) progress(next)
            percent = next
        }
        require(total == size && "sha256:" + sha.digest().joinToString("") { "%02x".format(it) } == digest)
    }

    @Suppress("DEPRECATION") // The integer flags overload also works on Android 10–12.
    fun matchesInstalledApp(context: Context, apk: File): Boolean {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val old = pm.getPackageInfo(context.packageName, flags)
        val incoming = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        val signers = old.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        return incoming.packageName == context.packageName && incoming.versionName == version &&
            incoming.longVersionCode == code && code > old.longVersionCode && signers.isNotEmpty() &&
            incoming.signingInfo?.apkContentsSigners?.toSet() == signers
    }
}

internal object GitHubReleases {
    // Never share headers, credentials or redirects with the translation service.
    private val client = OkHttpClient.Builder().followRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.MINUTES).build()

    private fun get(url: String) = client.newCall(Request.Builder().url(url).build()).execute()

    fun latest() = get(API).use { response ->
        check(response.code == 200)
        AndroidRelease.parse(JSONObject(checkNotNull(response.body).string()))
    }

    fun download(context: Context, release: AndroidRelease, progress: (Int) -> Unit): File {
        val folder = File(context.cacheDir, "updates").apply { mkdirs() }
        val tmp = File.createTempFile("download-", ".apk", folder)
        try {
            val response = get("$RELEASES/download/v${release.version}/$APK")
            val download = if (response.isRedirect) response.use {
                val location = checkNotNull(it.header("Location")).toHttpUrl()
                require(location.isHttps && location.port == 443 && location.username.isEmpty() &&
                    location.password.isEmpty() && location.host == "release-assets.githubusercontent.com")
                get(location.toString())
            } else response
            download.use {
                check(it.code == 200)
                val input = checkNotNull(it.body).byteStream()
                tmp.outputStream().buffered().use { out -> release.copyVerified(input, out, progress) }
            }
            require(release.matchesInstalledApp(context, tmp))
            val verified = File(folder, APK)
            check(tmp.renameTo(verified))
            return verified
        } finally {
            tmp.delete()
        }
    }
}
