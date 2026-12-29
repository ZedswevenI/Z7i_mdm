package com.suguna.mdm

import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.*
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.*
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey

/** Stands in for Android's hardware key store, which does not exist on a computer. */
object FakeKeyStore {
    val keys = HashMap<String, Key>()
    val public = HashMap<String, PublicKey>()

    fun install() {
        keys.clear(); public.clear()
        Security.removeProvider("AndroidKeyStore")
        Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "") {
            init {
                put("KeyStore.AndroidKeyStore", Store::class.java.name)
                put("KeyPairGenerator.EC", Pairs::class.java.name)
                put("KeyGenerator.AES", Aes::class.java.name)
            }
        })
    }

    private fun alias(s: AlgorithmParameterSpec) = s.javaClass.getMethod("getKeystoreAlias").invoke(s) as String

    class Pairs : KeyPairGeneratorSpi() {
        private lateinit var name: String
        override fun initialize(size: Int, r: SecureRandom?) = Unit
        override fun initialize(p: AlgorithmParameterSpec, r: SecureRandom?) { name = alias(p) }
        override fun generateKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair().also { keys[name] = it.private; public[name] = it.public }
    }

    class Aes : KeyGeneratorSpi() {
        private lateinit var name: String
        override fun engineInit(r: SecureRandom?) = Unit
        override fun engineInit(p: AlgorithmParameterSpec, r: SecureRandom?) { name = alias(p) }
        override fun engineInit(size: Int, r: SecureRandom?) = Unit
        override fun engineGenerateKey(): SecretKey = javax.crypto.spec.SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "AES").also { keys[name] = it }
    }

    private class Cert(private val key: PublicKey) : Certificate("X.509") {
        override fun getEncoded() = ByteArray(1)
        override fun verify(k: PublicKey?) = Unit
        override fun verify(k: PublicKey?, p: String?) = Unit
        override fun toString() = "test"
        override fun getPublicKey() = key
    }

    class Store : KeyStoreSpi() {
        override fun engineGetKey(a: String, p: CharArray?): Key? = keys[a]
        override fun engineGetCertificate(a: String): Certificate? = public[a]?.let(::Cert)
        override fun engineGetCertificateChain(a: String): Array<Certificate>? = engineGetCertificate(a)?.let { arrayOf(it) }
        override fun engineGetEntry(a: String, p: KeyStore.ProtectionParameter?): KeyStore.Entry = KeyStore.PrivateKeyEntry(keys[a] as PrivateKey, engineGetCertificateChain(a)) 
        override fun engineGetCreationDate(a: String?) = Date()
        override fun engineSetKeyEntry(a: String?, k: Key?, p: CharArray?, c: Array<out Certificate>?) = Unit
        override fun engineSetKeyEntry(a: String?, k: ByteArray?, c: Array<out Certificate>?) = Unit
        override fun engineSetCertificateEntry(a: String?, c: Certificate?) = Unit
        override fun engineDeleteEntry(a: String) { keys.remove(a); public.remove(a) }
        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
        override fun engineContainsAlias(a: String) = a in keys
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(a: String) = a in keys
        override fun engineIsCertificateEntry(a: String) = false
        override fun engineGetCertificateAlias(c: Certificate?): String? = null
        override fun engineStore(s: OutputStream?, p: CharArray?) = Unit
        override fun engineLoad(s: InputStream?, p: CharArray?) = Unit
        override fun engineLoad(p: KeyStore.LoadStoreParameter?) = Unit
    }
}
