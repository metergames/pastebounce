package com.metergames.pastebounce

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

class WrongCodeException : IOException("The PC refused the pairing code. Check it in Connection settings.")

class NotPasteBounceException :
    IOException("Something answered at that address, but not as your PC. Check the address and port, and the connection chosen in PasteBounce on the PC.")

class OtherVersionException : IOException("The versions don't match. Update PasteBounce on your phone and on your PC.")

/** The PC explained what went wrong with one item. The connection can still be used. */
class PcProblemException(message: String) : IOException(message)

/** This phone couldn't write down what arrived. */
class PhoneSaveException(cause: IOException) : IOException("Your phone couldn't save it: ${cause.message}", cause)

/** What the PC did with the items. Same numbers as Outcome in Protocol.cs. */
enum class Outcome { SAVED_ONLY, IMAGE_COPIED, FILES_COPIED, TEXT_COPIED }

/** One thing on the PC's waiting list. */
class WaitingItem(val id: String, val isText: Boolean, val name: String, val size: Long)

class WaitingItems(val revision: Long, val items: List<WaitingItem>)

/**
 * One encrypted connection to the PC. The wire format is described in Protocol.cs. Plain Java, no Android,
 * so that the tests can use exactly this code.
 */
class PcClient(
    private val host: String,
    private val port: Int,
    private val code: String,
    private val phoneId: String,
    private val phoneName: String
) : Closeable {
    private val socket = Socket()
    private lateinit var tls: SSLSocket
    private lateinit var input: DataInputStream
    private lateinit var output: DataOutputStream
    var pcName = ""
        private set

    /** Connects, encrypts, and checks the pairing code in both directions. There is no unencrypted way in. */
    fun connect(timeoutMs: Int) {
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.soTimeout = 15_000
        val fingerprint = encrypt()

        val magic = ByteArray(MAGIC.length).also(input::readFully)
        if (String(magic) != MAGIC) throw NotPasteBounceException()
        if (input.readUnsignedByte() != VERSION) throw OtherVersionException()
        val nonceS = ByteArray(16).also(input::readFully)
        val nonceC = ByteArray(16).also { SecureRandom().nextBytes(it) }
        output.write(nonceC)
        output.write(mac("client", fingerprint, nonceS, nonceC))
        output.flush()

        if (input.readUnsignedByte() != 1) throw WrongCodeException()
        val proof = ByteArray(32).also(input::readFully)
        if (!MessageDigest.isEqual(proof, mac("server", fingerprint, nonceC, nonceS))) throw NotPasteBounceException()
        pcName = readString()

        output.write(bytesOf(phoneId))
        writeString(phoneName)
        output.flush()
        tls.soTimeout = 60_000
    }

    /**
     * Returns the SHA-256 of the certificate the other side showed. It is self-signed, so on its own it proves
     * nothing. It is part of both proofs in [connect], and that is what shows someone in the middle the door.
     */
    private fun encrypt(): ByteArray {
        // A new context every time: a resumed session would skip showing the certificate.
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(OneSelfSignedCertificate), null)
        try {
            tls = context.socketFactory.createSocket(socket, host, port, true) as SSLSocket
            tls.enabledProtocols = tls.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
            tls.startHandshake()
        } catch (e: SSLException) {
            throw NotPasteBounceException().apply { initCause(e) }
        }
        input = DataInputStream(tls.inputStream.buffered())
        output = DataOutputStream(BufferedOutputStream(tls.outputStream, CHUNK + 16))
        return MessageDigest.getInstance("SHA-256").digest(tls.session.peerCertificates[0].encoded)
    }

    // ---- Phone to PC ----

    /** Announces how many items follow. */
    fun begin(count: Int) {
        output.writeByte(SEND)
        output.writeInt(count)
        output.flush()
    }

    fun sendFile(name: String, size: Long, data: InputStream, onBytes: (Long) -> Unit) = sendItem(0, name, size, data, onBytes)

    fun sendText(text: String) {
        val bytes = text.toByteArray()
        sendItem(1, "", bytes.size.toLong(), bytes.inputStream()) {}
    }

    fun finish(): Outcome = Outcome.values().getOrElse(input.readUnsignedByte()) { Outcome.SAVED_ONLY }

    private fun sendItem(kind: Int, name: String, size: Long, data: InputStream, onBytes: (Long) -> Unit) {
        output.writeByte(kind)
        writeString(name)
        output.writeLong(size)
        val buffer = ByteArray(CHUNK)
        var sent = 0L
        while (true) {
            val n = data.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            output.writeInt(n)
            output.write(buffer, 0, n)
            sent += n
            onBytes(sent)
        }
        output.writeInt(0)
        output.flush()
        readAnswer()
    }

    // ---- PC to phone ----

    fun list(): WaitingItems {
        output.writeByte(LIST)
        output.flush()
        val revision = input.readLong()
        val items = List(input.readInt()) {
            WaitingItem(readId(), input.readUnsignedByte() == 1, readString(), input.readLong())
        }
        return WaitingItems(revision, items)
    }

    /** Writes the item to [target]. It stays on the PC's list until [done] is called. */
    fun get(id: String, target: OutputStream, onBytes: (Long) -> Unit) {
        output.writeByte(GET)
        output.write(bytesOf(id))
        output.flush()
        readAnswer()
        var buffer = ByteArray(CHUNK)
        var got = 0L
        while (true) {
            val n = input.readInt()
            if (n == 0) break
            if (n < 0 || n > MAX_CHUNK) throw IOException("The PC sent something unexpected.")
            if (n > buffer.size) buffer = ByteArray(n)
            input.readFully(buffer, 0, n)
            try {
                target.write(buffer, 0, n)
            } catch (e: IOException) {
                throw PhoneSaveException(e)
            }
            got += n
            onBytes(got)
        }
        readAnswer()
    }

    /** Tells the PC that the item is safely stored here, so it can leave the list. */
    fun done(id: String) {
        output.writeByte(DONE)
        output.write(bytesOf(id))
        output.flush()
        readAnswer()
    }

    /** Blocks until the waiting list is different from [revision]. Uses no battery while nothing happens. */
    fun waitForChange(revision: Long) {
        output.writeByte(WAIT)
        output.writeLong(revision)
        output.flush()
        tls.soTimeout = QUIET_LIMIT
        while (input.readUnsignedByte() == 0) Unit // A sign of life, every few minutes.
        tls.soTimeout = 60_000
    }

    // ---- Small pieces ----

    private fun readAnswer() {
        if (input.readUnsignedByte() != 1) throw PcProblemException(readString())
    }

    private fun mac(role: String, vararg parts: ByteArray): ByteArray {
        val key = code.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
        return Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key.toByteArray(), "HmacSHA256"))
            update(role.toByteArray())
            parts.forEach(::update)
            doFinal()
        }
    }

    private fun writeString(s: String) {
        val bytes = s.take(500).toByteArray()
        output.writeShort(bytes.size)
        output.write(bytes)
    }

    private fun readString() = String(ByteArray(input.readUnsignedShort()).also(input::readFully))

    private fun readId() = ByteArray(ID_LENGTH).also(input::readFully).joinToString("") { "%02x".format(it) }

    private fun bytesOf(id: String): ByteArray {
        require(id.length == ID_LENGTH * 2)
        return ByteArray(ID_LENGTH) { id.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** Can be called from another thread, to interrupt whatever is going on. */
    override fun close() = socket.close()

    /**
     * The PC makes its own certificate, so no authority can vouch for it. This only checks that there is exactly
     * one, that it is valid today and that it was signed with its own key. Who it belongs to is checked right
     * afterwards with the pairing code, see [connect].
     */
    @Suppress("CustomX509TrustManager")
    private object OneSelfSignedCertificate : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
            val certificate = chain?.singleOrNull() ?: throw CertificateException("Expected exactly one certificate.")
            certificate.checkValidity()
            try {
                certificate.verify(certificate.publicKey)
            } catch (e: java.security.GeneralSecurityException) {
                throw CertificateException("The certificate isn't self-signed.", e)
            }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?): Unit =
            throw CertificateException("This side never accepts connections.")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val MAGIC = "PBNC"
        const val VERSION = 2
        const val ID_LENGTH = 16
        const val CHUNK = 64 * 1024
        const val MAX_CHUNK = 1 shl 20

        /** The PC says something at least every 5 minutes. */
        const val QUIET_LIMIT = 11 * 60_000

        const val SEND = 1
        const val LIST = 2
        const val GET = 3
        const val DONE = 4
        const val WAIT = 5
    }
}
