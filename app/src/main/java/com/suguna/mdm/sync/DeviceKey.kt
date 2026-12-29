package com.suguna.mdm.sync

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** The tablet's identity. The private key is created in the Android Keystore and can never leave it. */
object DeviceKey {
    private const val ALIAS = "mdm_identity"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** X.509 public key in base64, created on first use. */
    fun publicKey(): String {
        val certificate = store().getCertificate(ALIAS) ?: run { create(); store().getCertificate(ALIAS) }
        return Base64.encodeToString(certificate.publicKey.encoded, Base64.NO_WRAP)
    }

    private fun create() {
        fun generate(strongBox: Boolean) = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .apply { if (strongBox && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true) }
                    .build()
            )
            generateKeyPair()
        }
        // A separate security chip where the tablet has one
        if (Build.VERSION.SDK_INT >= 28 && runCatching { generate(true) }.isSuccess) return
        generate(false)
    }

    fun sign(text: String): String {
        val entry = store().getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        return Base64.encodeToString(Signature.getInstance("SHA256withECDSA").run { initSign(entry.privateKey); update(text.toByteArray()); sign() }, Base64.NO_WRAP)
    }
}
