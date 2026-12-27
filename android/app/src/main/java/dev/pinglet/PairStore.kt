package dev.pinglet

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

/** Pairing data is encrypted with a non-exportable Android Keystore key. */
class PairStore(context: Context) {
    private val prefs = context.getSharedPreferences("pinglet", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("pinglet-pair", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("pinglet-pair", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun save(value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString("pair", Base64.encodeToString(data, Base64.NO_WRAP)).apply()
    }
    fun load(): JSONObject? = runCatching {
        val data = Base64.decode(prefs.getString("pair", null) ?: return null, Base64.NO_WRAP)
        require(data.size > 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        JSONObject(String(cipher.doFinal(data.copyOfRange(12, data.size)), Charsets.UTF_8))
    }.getOrNull()
    fun clear() { prefs.edit().remove("pair").apply() }
    fun hasPair(): Boolean = prefs.contains("pair")
    fun linkEnabled(): Boolean = prefs.getBoolean("link_enabled", true)
    fun setLinkEnabled(enabled: Boolean) { prefs.edit().putBoolean("link_enabled", enabled).apply() }
    fun blocked(): Set<String> = prefs.getStringSet("blocked", emptySet())?.toSet() ?: emptySet()
    fun setBlocked(packages: Set<String>) { prefs.edit().putStringSet("blocked", packages.toSet()).apply() }
}
