package io.github.andrewhnn.foldsync.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.andrewhnn.foldsync.protocol.Crypto
import io.github.andrewhnn.foldsync.protocol.PairingUri
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Device identity and the single v1 pairing. pairKey is stored wrapped with an AES-GCM key that
 * lives in the Android Keystore (non-exportable), so the prefs file alone does not reveal it.
 */
class PairingStore private constructor(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("pairing", Context.MODE_PRIVATE)

    data class Pairing(val macDeviceId: String, val macName: String, val keys: Crypto.Keys)

    /** This install's deviceId: random lowercase UUID, generated once. */
    val deviceId: String
        @Synchronized get() = prefs.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString()
            .lowercase().also { prefs.edit().putString(KEY_DEVICE_ID, it).apply() }

    val isPaired: Boolean get() = prefs.contains(KEY_WRAPPED)

    val macName: String? get() = prefs.getString(KEY_MAC_NAME, null)

    fun save(p: PairingUri) {
        prefs.edit()
            .putString(KEY_MAC_ID, p.macDeviceId)
            .putString(KEY_MAC_NAME, p.macName)
            .putString(KEY_WRAPPED, wrap(p.pairKey))
            .apply()
        cached = null
    }

    fun updateMacName(name: String) {
        if (name.isNotBlank() && name != macName) prefs.edit().putString(KEY_MAC_NAME, name).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_MAC_ID).remove(KEY_MAC_NAME).remove(KEY_WRAPPED).apply()
        cached = null
    }

    @Volatile private var cached: Pairing? = null

    /** Loads the pairing and derives the direction keys; null if not paired or unwrap fails. */
    fun load(): Pairing? {
        cached?.let { return it }
        val wrapped = prefs.getString(KEY_WRAPPED, null) ?: return null
        val pairKey = unwrap(wrapped) ?: return null
        return Pairing(
            macDeviceId = prefs.getString(KEY_MAC_ID, "").orEmpty(),
            macName = prefs.getString(KEY_MAC_NAME, "").orEmpty(),
            keys = Crypto.deriveKeys(pairKey),
        ).also {
            pairKey.fill(0)
            cached = it
        }
    }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun wrap(plain: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        return Base64.getEncoder().encodeToString(byteArrayOf(iv.size.toByte()) + iv + ct)
    }

    private fun unwrap(stored: String): ByteArray? = try {
        val all = Base64.getDecoder().decode(stored)
        val ivLen = all[0].toInt()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, all, 1, ivLen))
        cipher.doFinal(all, 1 + ivLen, all.size - 1 - ivLen)
    } catch (e: Exception) {
        null
    }

    companion object {
        @Volatile private var instance: PairingStore? = null

        fun get(context: Context): PairingStore =
            instance ?: synchronized(this) { instance ?: PairingStore(context).also { instance = it } }

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val WRAP_ALIAS = "foldsync_pairkey_wrap"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_MAC_ID = "mac_id"
        private const val KEY_MAC_NAME = "mac_name"
        private const val KEY_WRAPPED = "pair_key_wrapped"
    }
}
