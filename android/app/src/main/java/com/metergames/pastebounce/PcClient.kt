package com.metergames.pastebounce

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class WrongCodeException : IOException("The PC refused the pairing code. Check it in Connection settings.")
class NotPasteBounceException : IOException("Something else answered at that address, not your PC. Check the address and port.")
class PcSaveException(message: String) : IOException(message)

/** What the PC did with the items. Same numbers as Outcome in Protocol.cs. */
enum class Outcome { SAVED_ONLY, IMAGE_COPIED, FILES_COPIED, TEXT_COPIED }

/** One connection to the PC. The wire format is described in Protocol.cs. Plain Java sockets, no Android. */
class PcClient(private val host: String, private val port: Int, private val code: String) : Closeable {
    private val socket = Socket()
    private lateinit var input: DataInputStream
    private lateinit var output: DataOutputStream
    var pcName = ""
        private set

    /** Connects and checks the pairing code in both directions. */
    fun connect(timeoutMs: Int) {
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.soTimeout = 15_000
        input = DataInputStream(socket.getInputStream().buffered())
        output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), CHUNK + 16))

        val magic = ByteArray(5).also(input::readFully)
        if (!magic.contentEquals(MAGIC)) throw NotPasteBounceException()
        val nonceS = ByteArray(16).also(input::readFully)
        val nonceC = ByteArray(16).also { SecureRandom().nextBytes(it) }
        output.write(nonceC)
        output.write(mac("client", nonceS, nonceC))
        output.flush()

        if (input.readUnsignedByte() != 1) throw WrongCodeException()
        val proof = ByteArray(32).also(input::readFully)
        if (!MessageDigest.isEqual(proof, mac("server", nonceC, nonceS))) throw NotPasteBounceException()
        pcName = readString()
        socket.soTimeout = 60_000
    }

    /** Announces how many items follow. Zero is a connection test. */
    fun begin(count: Int) {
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
        if (input.readUnsignedByte() != 1) throw PcSaveException(readString())
    }

    private fun mac(role: String, first: ByteArray, second: ByteArray): ByteArray {
        val key = code.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
        return Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key.toByteArray(), "HmacSHA256"))
            update(role.toByteArray())
            update(first)
            doFinal(second)
        }
    }

    private fun writeString(s: String) {
        val bytes = s.take(500).toByteArray()
        output.writeShort(bytes.size)
        output.write(bytes)
    }

    private fun readString() = String(ByteArray(input.readUnsignedShort()).also(input::readFully))

    override fun close() = socket.close()

    private companion object {
        const val CHUNK = 64 * 1024
        val MAGIC = byteArrayOf('P'.code.toByte(), 'B'.code.toByte(), 'N'.code.toByte(), 'C'.code.toByte(), 1)
    }
}
