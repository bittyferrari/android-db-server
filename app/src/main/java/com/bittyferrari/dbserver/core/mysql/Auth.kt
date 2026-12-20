package com.bittyferrari.dbserver.core.mysql

import java.security.MessageDigest
import java.security.SecureRandom

/** MySQL 的兩種密碼驗證。伺服器知道明文密碼，所以 caching_sha2 永遠走「快速驗證」。 */
object Auth {
    const val NATIVE = "mysql_native_password"
    const val CACHING_SHA2 = "caching_sha2_password"

    private val rnd = SecureRandom()

    fun nonce(): ByteArray = ByteArray(20) { (rnd.nextInt(94) + 33).toByte() }.also { b ->
        // 避開 '\0' 和 '$'
        for (i in b.indices) if (b[i] == '$'.code.toByte()) b[i] = 'A'.code.toByte()
    }

    private fun sha1(vararg parts: ByteArray) = MessageDigest.getInstance("SHA-1").run { parts.forEach { update(it) }; digest() }
    private fun sha256(vararg parts: ByteArray) = MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }

    private fun xor(a: ByteArray, b: ByteArray) = ByteArray(a.size) { (a[it].toInt() xor b[it].toInt()).toByte() }

    /** SHA1(pw) XOR SHA1(nonce + SHA1(SHA1(pw))) */
    fun checkNative(password: String, nonce: ByteArray, resp: ByteArray): Boolean {
        if (password.isEmpty()) return resp.isEmpty()
        val s1 = sha1(password.toByteArray(Charsets.UTF_8))
        val expected = xor(s1, sha1(nonce, sha1(s1)))
        return MessageDigest.isEqual(expected, resp)
    }

    /** XOR(SHA256(pw), SHA256(SHA256(SHA256(pw)) + nonce)) */
    fun checkCachingSha2(password: String, nonce: ByteArray, resp: ByteArray): Boolean {
        if (password.isEmpty()) return resp.isEmpty() || (resp.size == 1 && resp[0] == 0.toByte())
        val s1 = sha256(password.toByteArray(Charsets.UTF_8))
        val expected = xor(s1, sha256(sha256(s1), nonce))
        return MessageDigest.isEqual(expected, resp)
    }
}
