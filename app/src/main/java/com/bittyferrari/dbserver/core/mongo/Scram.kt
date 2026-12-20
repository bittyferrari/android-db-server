package com.bittyferrari.dbserver.core.mongo

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** SCRAM-SHA-1 / SCRAM-SHA-256 伺服器端（MongoDB 的帳密驗證）。 */
class ScramServer(private val mechanism: String, private val user: String, private val password: String) {
    private val sha256 = mechanism == "SCRAM-SHA-256"
    private val macAlg = if (sha256) "HmacSHA256" else "HmacSHA1"
    private val hashAlg = if (sha256) "SHA-256" else "SHA-1"
    private val iterations = if (sha256) 15000 else 10000
    private val salt = ByteArray(if (sha256) 28 else 16).also { SecureRandom().nextBytes(it) }

    private var clientFirstBare = ""
    private var serverFirst = ""
    private var nonce = ""
    var done = false
        private set
    var username = ""
        private set

    /** 回傳 server-first-message；帳號不對丟例外 */
    fun start(clientFirst: String): String {
        // gs2 header "n,," 之後是 bare
        val parts = clientFirst.split(',', limit = 3)
        if (parts.size < 3) throw authFailed()
        clientFirstBare = parts[2]
        val attrs = parseAttrs(clientFirstBare)
        username = (attrs["n"] ?: throw authFailed()).replace("=2C", ",").replace("=3D", "=")
        val clientNonce = attrs["r"] ?: throw authFailed()
        val serverNonce = Base64.getEncoder().encodeToString(ByteArray(24).also { SecureRandom().nextBytes(it) })
        nonce = clientNonce + serverNonce
        serverFirst = "r=$nonce,s=${Base64.getEncoder().encodeToString(salt)},i=$iterations"
        return serverFirst
    }

    /** 驗證 client-final-message，回傳 server-final-message */
    fun finish(clientFinal: String): String {
        if (username != user) throw authFailed()
        val attrs = parseAttrs(clientFinal)
        if (attrs["r"] != nonce) throw authFailed()
        val proof = Base64.getDecoder().decode(attrs["p"] ?: throw authFailed())
        val withoutProof = clientFinal.substringBeforeLast(",p=")
        val authMessage = "$clientFirstBare,$serverFirst,$withoutProof"

        val pw = if (sha256) password else md5Hex("$user:mongo:$password")
        val salted = hi(pw.toByteArray(Charsets.UTF_8), salt, iterations)
        val clientKey = hmac(salted, "Client Key".toByteArray())
        val storedKey = MessageDigest.getInstance(hashAlg).digest(clientKey)
        val clientSig = hmac(storedKey, authMessage.toByteArray())
        val expectedProof = ByteArray(clientKey.size) { (clientKey[it].toInt() xor clientSig[it].toInt()).toByte() }
        if (!MessageDigest.isEqual(expectedProof, proof)) throw authFailed()
        val serverKey = hmac(salted, "Server Key".toByteArray())
        val serverSig = hmac(serverKey, authMessage.toByteArray())
        done = true
        return "v=" + Base64.getEncoder().encodeToString(serverSig)
    }

    private fun parseAttrs(s: String): Map<String, String> =
        s.split(',').filter { it.length >= 2 && it[1] == '=' }.associate { it.substring(0, 1) to it.substring(2) }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance(macAlg).run { init(SecretKeySpec(key, macAlg)); doFinal(data) }

    private fun hi(pw: ByteArray, salt: ByteArray, iter: Int): ByteArray {
        val mac = Mac.getInstance(macAlg).apply { init(SecretKeySpec(pw, macAlg)) }
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(iter - 1) {
            u = mac.doFinal(u)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return out
    }

    private fun md5Hex(s: String) = com.bittyferrari.dbserver.core.hex(MessageDigest.getInstance("MD5").digest(s.toByteArray()))

    companion object {
        fun authFailed() = MongoError(18, "AuthenticationFailed", "Authentication failed.")
    }
}
