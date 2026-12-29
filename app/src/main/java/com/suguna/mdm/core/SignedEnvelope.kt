package com.suguna.mdm.core

import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** A message from the server whose signature has been checked. There is no other way to create one. */
class SignedEnvelope private constructor(val type: String, val payload: JSONObject) {

    companion object {
        private const val MAX_LENGTH = 2_000_000

        fun publicKey(base64: String): PublicKey =
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64)))

        /** Returns null unless the text is a correctly signed ES256 message of the [expectedType]. */
        fun open(text: String, key: PublicKey, expectedType: String): SignedEnvelope? {
            if (text.length > MAX_LENGTH) return null
            return try {
                val parts = text.split('.')
                if (parts.size != 3) return null
                val decoder = Base64.getUrlDecoder()
                val header = JSONObject(String(decoder.decode(parts[0]), Charsets.UTF_8))
                if (header.getString("alg") != "ES256" || header.getString("typ") != expectedType) return null
                val verifier = Signature.getInstance("SHA256withECDSA")
                verifier.initVerify(key)
                verifier.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
                if (!verifier.verify(toDer(decoder.decode(parts[2])))) return null
                SignedEnvelope(expectedType, JSONObject(String(decoder.decode(parts[1]), Charsets.UTF_8)))
            } catch (_: Exception) {
                null
            }
        }

        /** JWS carries the two signature numbers side by side; Java wants them as an ASN.1 sequence. */
        private fun toDer(raw: ByteArray): ByteArray {
            require(raw.size == 64)
            val numbers = listOf(raw.copyOfRange(0, 32), raw.copyOfRange(32, 64)).map { BigInteger(1, it).toByteArray() }
            val body = numbers.fold(ByteArray(0)) { all, n -> all + byteArrayOf(0x02, n.size.toByte()) + n }
            return byteArrayOf(0x30, body.size.toByte()) + body
        }
    }
}
