package io.github.andrewhnn.foldsync.watch.unlock

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * The watch's signing key, in the Android Keystore. It only signs while the watch is unlocked, so a signature means
 * someone entered its PIN. The watch locks once it is off the wrist and its screen turns off, not the moment it comes off.
 */
object WatchKey {
    private const val ALIAS = "mac-unlock"
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    fun publicKey(): ByteArray {
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setUnlockedDeviceRequired(true)
                        .build(),
                )
                generateKeyPair()
            }
        }
        return Wire.encodeKey(store.getCertificate(ALIAS).publicKey)
    }

    /** Null when the Keystore refuses, which is what it does while the watch is locked. */
    fun sign(message: ByteArray): ByteArray? = runCatching {
        Signature.getInstance("SHA256withECDSA").run {
            initSign(store.getKey(ALIAS, null) as PrivateKey)
            update(message)
            sign()
        }
    }.getOrNull()
}

/** The paired Mac's public key. */
class PairedMac(context: Context) {
    private val prefs = context.getSharedPreferences("mac", Context.MODE_PRIVATE)

    var key: ByteArray?
        get() = prefs.getString("key", null)?.let { Base64.decode(it, Base64.NO_WRAP) }
        set(value) = prefs.edit().putString("key", value?.let { Base64.encodeToString(it, Base64.NO_WRAP) }).apply()
}
