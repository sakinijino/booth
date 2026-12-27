package com.sakinijino.booth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun supportedPair(source: String, target: String) =
    source != target && (source == "zh" || source == "en" || target == "zh" || target == "en")

data class BoothConfig(
    val appKey: String = "",
    val accessKey: String = "",
    val apiKey: String = "",
    val singleKey: Boolean = appKey.isBlank() && accessKey.isBlank(),
    val resourceId: String = "volc.service_type.10053",
    val source: String = "en",
    val target: String = "zh",
    val mode: String = "s2s",
    val volume: Int = 100,
    val showSource: Boolean = true,
    val autoScroll: Boolean = true,
    val enZhTerms: String = "",
) {
    val ready get() = resourceId.isNotBlank() &&
        if (singleKey) apiKey.isNotBlank() else appKey.isNotBlank() && accessKey.isNotBlank()
    override fun toString() = "BoothConfig($source → $target, $mode)"
}

internal class ConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("booth", Context.MODE_PRIVATE)
    private val alias = "booth-credentials"
    private val cipher get() = Cipher.getInstance("AES/GCM/NoPadding")
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return generator.generateKey()
    }

    fun load(): BoothConfig {
        val keys = prefs.getString("credentials", null)?.let {
            val bytes = Base64.decode(it, Base64.NO_WRAP)
            val gcm = cipher
            gcm.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
            JSONObject(String(gcm.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        }
        val defaults = BoothConfig()
        return BoothConfig(
            appKey = keys?.getString("app") ?: "",
            accessKey = keys?.getString("access") ?: "",
            apiKey = keys?.optString("api") ?: "",
            enZhTerms = keys?.optString("enZhTerms") ?: "",
            singleKey = prefs.getBoolean("singleKey", keys == null),
            resourceId = prefs.getString("resource", null) ?: defaults.resourceId,
            source = prefs.getString("source", null) ?: defaults.source,
            target = prefs.getString("target", null) ?: defaults.target,
            mode = prefs.getString("mode", null) ?: defaults.mode,
            volume = prefs.getInt("volume", defaults.volume),
            showSource = prefs.getBoolean("sourceVisible", defaults.showSource),
            autoScroll = prefs.getBoolean("follow", defaults.autoScroll),
        )
    }

    fun save(old: BoothConfig, next: BoothConfig) {
        val edit = prefs.edit()
        if (old.appKey != next.appKey || old.accessKey != next.accessKey ||
            old.apiKey != next.apiKey || old.enZhTerms != next.enZhTerms) {
            if (next.appKey.isEmpty() && next.accessKey.isEmpty() && next.apiKey.isEmpty() && next.enZhTerms.isEmpty()) {
                edit.remove("credentials")
            } else {
                val data = JSONObject().put("app", next.appKey).put("access", next.accessKey).put("api", next.apiKey)
                    .put("enZhTerms", next.enZhTerms)
                val gcm = cipher
                gcm.init(Cipher.ENCRYPT_MODE, key(true))
                val bytes = gcm.iv + gcm.doFinal(data.toString().toByteArray())
                edit.putString("credentials", Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
        }
        edit.putBoolean("singleKey", next.singleKey).putString("resource", next.resourceId).putString("source", next.source)
            .putString("target", next.target).putString("mode", next.mode).putInt("volume", next.volume)
            .putBoolean("sourceVisible", next.showSource).putBoolean("follow", next.autoScroll).apply()
    }
}
