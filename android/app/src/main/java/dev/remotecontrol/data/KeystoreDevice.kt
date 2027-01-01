package dev.remotecontrol.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.remotecontrol.net.DeviceKey
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** This phone's own key, made inside the Android Keystore: it can sign, but nobody can copy it out of the phone. */
object KeystoreDevice : DeviceKey {
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "rc-device"

    override val name: String get() {
        val maker = android.os.Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        val model = android.os.Build.MODEL.orEmpty()
        return (if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model").trim().ifEmpty { "Phone" }
    }

    @Synchronized private fun store(): KeyStore {
        val ks = KeyStore.getInstance(STORE).apply { load(null) }
        if (!ks.containsAlias(ALIAS)) KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).run {
            initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build())
            generateKeyPair()
        }
        return ks
    }
    override fun publicKey(): String = Base64.encodeToString(store().getCertificate(ALIAS).publicKey.encoded, Base64.NO_WRAP)
    override fun sign(data: ByteArray): String {
        val key = store().getKey(ALIAS, null) as java.security.PrivateKey
        return Base64.encodeToString(Signature.getInstance("SHA256withECDSA").run { initSign(key); update(data); sign() }, Base64.NO_WRAP)
    }
}
