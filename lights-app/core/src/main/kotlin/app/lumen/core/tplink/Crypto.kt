package app.lumen.core.tplink

import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run {
    parts.forEach { update(it) }
    digest()
}

internal fun sha1(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(b)

internal fun md5(b: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(b)

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

internal fun Int.bytesBE(): ByteArray = ByteBuffer.allocate(4).putInt(this).array()

internal fun aesCbc(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray =
    Cipher.getInstance("AES/CBC/PKCS5Padding").run {
        init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        doFinal(data)
    }

/** The "autokey" XOR cipher that older Kasa devices use on port 9999. */
object XorCipher {
    private const val INITIAL_KEY = 171

    fun encrypt(plain: ByteArray): ByteArray {
        var key = INITIAL_KEY
        return ByteArray(plain.size) { i ->
            val c = (plain[i].toInt() and 0xff) xor key
            key = c
            c.toByte()
        }
    }

    fun decrypt(cipher: ByteArray): ByteArray {
        var key = INITIAL_KEY
        return ByteArray(cipher.size) { i ->
            val c = cipher[i].toInt() and 0xff
            val p = c xor key
            key = c
            p.toByte()
        }
    }
}

/**
 * KLAP session keys, derived from both handshake seeds and the auth hash.
 * Mirrors python-kasa's KlapEncryptionSession, which the lights' firmware is tested against.
 */
class KlapSession(localSeed: ByteArray, remoteSeed: ByteArray, authHash: ByteArray) {
    private val key = sha256("lsk".encodeToByteArray(), localSeed, remoteSeed, authHash).copyOf(16)
    private val ivBase: ByteArray
    private val sig = sha256("ldk".encodeToByteArray(), localSeed, remoteSeed, authHash).copyOf(28)

    var seq: Int
        private set

    init {
        val fullIv = sha256("iv".encodeToByteArray(), localSeed, remoteSeed, authHash)
        ivBase = fullIv.copyOf(12)
        seq = ByteBuffer.wrap(fullIv, 28, 4).int
    }

    private fun iv(s: Int) = ivBase + s.bytesBE()

    /** Encrypts and signs one request; returns the body and the sequence number for the URL. */
    @Synchronized
    fun encrypt(plain: ByteArray): Pair<ByteArray, Int> {
        seq += 1
        val ct = aesCbc(Cipher.ENCRYPT_MODE, key, iv(seq), plain)
        val signature = sha256(sig, seq.bytesBE(), ct)
        return (signature + ct) to seq
    }

    fun decrypt(body: ByteArray, forSeq: Int): ByteArray =
        aesCbc(Cipher.DECRYPT_MODE, key, iv(forSeq), body.copyOfRange(32, body.size))

    /** For tests and the fake device: the server side of [encrypt]. */
    internal fun decryptRequest(body: ByteArray, forSeq: Int): ByteArray {
        val ct = body.copyOfRange(32, body.size)
        check(sha256(sig, forSeq.bytesBE(), ct).contentEquals(body.copyOf(32))) { "bad KLAP signature" }
        return aesCbc(Cipher.DECRYPT_MODE, key, iv(forSeq), ct)
    }

    internal fun encryptResponse(plain: ByteArray, forSeq: Int): ByteArray {
        val ct = aesCbc(Cipher.ENCRYPT_MODE, key, iv(forSeq), plain)
        return sha256(sig, forSeq.bytesBE(), ct) + ct
    }
}

/** The two KLAP flavours. V1 is used by older Kasa firmware, V2 by Tapo and newer Kasa. */
enum class KlapVersion {
    V1, V2;

    fun authHash(username: String, password: String): ByteArray = when (this) {
        V1 -> md5(md5(username.encodeToByteArray()) + md5(password.encodeToByteArray()))
        V2 -> sha256(sha1(username.encodeToByteArray()), sha1(password.encodeToByteArray()))
    }

    fun serverHash(local: ByteArray, remote: ByteArray, auth: ByteArray): ByteArray = when (this) {
        V1 -> sha256(local, auth)
        V2 -> sha256(local, remote, auth)
    }

    fun clientHash(local: ByteArray, remote: ByteArray, auth: ByteArray): ByteArray = when (this) {
        V1 -> sha256(remote, auth)
        V2 -> sha256(remote, local, auth)
    }
}
