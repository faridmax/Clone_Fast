package fr.clonefast.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Canal chiffré (ECDH P-256 + AES-GCM) au-dessus d'un socket.
 *
 * L'émetteur s'engage (hash) sur sa clé avant de voir celle du récepteur : un intrus sur le Wi-Fi
 * ne peut donc pas fabriquer deux sessions affichant le même [code]. C'est la comparaison de ce
 * code par l'utilisateur, sur les deux écrans, qui authentifie la connexion.
 */
class SecureChannel private constructor(
    val code: String,
    val input: DataInputStream,
    val output: DataOutputStream,
) {
    companion object {
        private val MAGIC = "CLONEFAST1".toByteArray()
        private const val NONCE = 32

        fun handshake(socket: Socket, isSender: Boolean): SecureChannel {
            val rawIn = DataInputStream(socket.getInputStream().buffered(1 shl 16))
            val rawOut = DataOutputStream(socket.getOutputStream().buffered(1 shl 16))
            val keys = KeyPairGenerator.getInstance("EC")
                .apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val myPub = keys.public.encoded
            val myNonce = ByteArray(NONCE).also { SecureRandom().nextBytes(it) }

            fun sendKey() {
                rawOut.writeShort(myPub.size)
                rawOut.write(myPub)
                rawOut.write(myNonce)
                rawOut.flush()
            }

            rawOut.write(MAGIC)
            if (isSender) rawOut.write(sha256(myPub, myNonce))
            rawOut.flush()

            if (!readBytes(rawIn, MAGIC.size).contentEquals(MAGIC)) throw IOException("Appareil incompatible")
            val commitment = if (isSender) null else readBytes(rawIn, 32)
            if (!isSender) sendKey()
            val pubSize = rawIn.readUnsignedShort()
            if (pubSize > 512) throw IOException("Appareil incompatible")
            val peerPub = readBytes(rawIn, pubSize)
            val peerNonce = readBytes(rawIn, NONCE)
            if (isSender) {
                sendKey()
            } else if (!MessageDigest.isEqual(commitment, sha256(peerPub, peerNonce))) {
                throw IOException("Connexion non sécurisée")
            }

            val peerKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerPub))
            val secret = KeyAgreement.getInstance("ECDH")
                .apply { init(keys.private); doPhase(peerKey, true) }.generateSecret()
            val transcript = if (isSender) sha256(myPub, peerPub, myNonce, peerNonce)
            else sha256(peerPub, myPub, peerNonce, myNonce)

            // HKDF : extraction puis expansion d'une clé par sens.
            val prk = hmac(transcript, secret)
            val senderKey = SecretKeySpec(hmac(prk, "emetteur".toByteArray() + 1), "AES")
            val receiverKey = SecretKeySpec(hmac(prk, "recepteur".toByteArray() + 1), "AES")
            val sas = ByteBuffer.wrap(sha256("code".toByteArray(), transcript)).int.toLong() and 0xffffffffL
            return SecureChannel(
                code = (sas % 1_000_000).toString().padStart(6, '0'),
                input = DataInputStream(SealedInput(rawIn, if (isSender) receiverKey else senderKey)),
                output = DataOutputStream(SealedOutput(rawOut, if (isSender) senderKey else receiverKey)),
            )
        }

        private fun readBytes(input: DataInputStream, n: Int) = ByteArray(n).also { input.readFully(it) }

        private fun sha256(vararg parts: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    }
}

private const val FRAME = 128 * 1024
private const val TAG = 16

private class FrameCipher(private val mode: Int, private val key: SecretKeySpec) {
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private var counter = 0L

    /** Compteur unique par trame : jamais deux fois le même IV, et toute trame déplacée est rejetée. */
    fun next(): Cipher {
        val iv = ByteBuffer.allocate(12).putInt(0).putLong(counter++).array()
        cipher.init(mode, key, GCMParameterSpec(TAG * 8, iv))
        return cipher
    }
}

private class SealedOutput(private val out: DataOutputStream, key: SecretKeySpec) : OutputStream() {
    private val cipher = FrameCipher(Cipher.ENCRYPT_MODE, key)
    private val buf = ByteArray(FRAME)
    private var n = 0

    override fun write(b: Int) {
        if (n == FRAME) seal()
        buf[n++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        var o = off
        var left = len
        while (left > 0) {
            if (n == FRAME) seal()
            val c = minOf(left, FRAME - n)
            System.arraycopy(b, o, buf, n, c)
            n += c; o += c; left -= c
        }
    }

    private fun seal() {
        if (n == 0) return
        val sealed = cipher.next().doFinal(buf, 0, n)
        out.writeInt(sealed.size)
        out.write(sealed)
        n = 0
    }

    override fun flush() {
        seal()
        out.flush()
    }
}

private class SealedInput(private val input: DataInputStream, key: SecretKeySpec) : InputStream() {
    private val cipher = FrameCipher(Cipher.DECRYPT_MODE, key)
    private val frame = ByteArray(FRAME + TAG)
    private var plain = ByteArray(0)
    private var pos = 0

    private fun fill(): Boolean {
        if (pos < plain.size) return true
        val len = try { input.readInt() } catch (_: EOFException) { return false }
        if (len <= TAG || len > frame.size) throw IOException("Flux corrompu")
        input.readFully(frame, 0, len)
        plain = cipher.next().doFinal(frame, 0, len)
        pos = 0
        return true
    }

    override fun read(): Int = if (fill()) plain[pos++].toInt() and 0xff else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val c = minOf(len, plain.size - pos)
        System.arraycopy(plain, pos, b, off, c)
        pos += c
        return c
    }
}
