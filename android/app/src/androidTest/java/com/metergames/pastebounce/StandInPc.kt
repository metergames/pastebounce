package com.metergames.pastebounce

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import kotlin.concurrent.thread

/**
 * Just enough of the PC app to test the phone app on an emulator, because the real one only runs on Windows.
 * The wire format is described in Protocol.cs, and tests/ProtocolHarness.kt checks it against the real PC app.
 */
class StandInPc(private val code: String, private val newest: Int = 3, private val oldest: Int = 3) : AutoCloseable {
    class Item(val name: String, val isText: Boolean, val bytes: ByteArray, val size: Long = bytes.size.toLong())

    /** What the phone has sent. */
    val received = CopyOnWriteArrayList<Item>()

    /** The number of everything it asked for: 1 sends something, 2 asks what is waiting. */
    val requests = CopyOnWriteArrayList<Int>()

    /** What the phone may collect, by its 32-digit id. The PC doesn't answer while a test holds the lock of this. */
    val waiting = LinkedHashMap<String, Item>()

    private val key = "stand-in-pc-${System.nanoTime()}"
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val server: SSLServerSocket
    val port get() = server.localPort

    init {
        val digests = arrayOf(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(key, KeyProperties.PURPOSE_SIGN).setDigests(*digests).build())
            generateKeyPair() // Comes with a self-signed certificate, just like the PC app's.
        }
        val context = SSLContext.getInstance("TLS").apply { init(arrayOf(OwnKey()), null, null) }
        server = context.serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        thread(isDaemon = true) {
            while (!server.isClosed) {
                try {
                    val phone = server.accept() as SSLSocket
                    thread(isDaemon = true) { phone.use(::serve) }
                } catch (_: SocketException) {
                    break // Closed.
                }
            }
        }
    }

    /** Android would pick any key in the store, also one that a crashed test left behind. */
    private inner class OwnKey : X509ExtendedKeyManager() {
        override fun chooseServerAlias(keyType: String?, issuers: Array<Principal>?, socket: Socket?) = key
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<Principal>?, engine: SSLEngine?) = key
        override fun getServerAliases(keyType: String?, issuers: Array<Principal>?) = arrayOf(key)
        override fun getCertificateChain(alias: String?) = arrayOf(keys.getCertificate(key) as X509Certificate)
        override fun getPrivateKey(alias: String?) = keys.getKey(key, null) as PrivateKey
        override fun chooseClientAlias(keyType: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = null
        override fun getClientAliases(keyType: String?, issuers: Array<Principal>?) = null
    }

    private fun serve(phone: SSLSocket) {
        try {
            val input = DataInputStream(phone.inputStream.buffered())
            val output = DataOutputStream(phone.outputStream.buffered())
            if (greet(input, output)) {
                while (true) {
                    val request = input.readUnsignedByte()
                    requests += request
                    if (request == 5) waitForMore(input, output) else answer(request, input, output)
                }
            }
        } catch (_: EOFException) {
        } catch (_: SSLException) {
        } catch (_: SocketException) {
        }
    }

    private fun greet(input: DataInputStream, output: DataOutputStream): Boolean {
        val certificate = MessageDigest.getInstance("SHA-256").digest(keys.getCertificate(key).encoded)
        val nonceS = ByteArray(16).also { SecureRandom().nextBytes(it) }
        output.write("PBNC".toByteArray())
        output.write(newest)
        output.write(oldest)
        output.write(nonceS)
        output.flush()

        input.bytes(2) // The versions the phone speaks. It hangs up by itself if there is none in common.
        val nonceC = input.bytes(16)
        val right = input.bytes(32).contentEquals(mac("client", certificate, nonceS, nonceC))
        output.write(if (right) 1 else 2)
        if (right) {
            output.write(mac("server", certificate, nonceC, nonceS))
            output.text("Test PC")
        }
        output.flush()
        if (!right) return false
        input.bytes(16) // The phone's id and name.
        input.text()
        return true
    }

    /** Says every now and then that nothing has changed, until something is waiting. */
    private fun waitForMore(input: DataInputStream, output: DataOutputStream) {
        input.readLong()
        while (true) {
            val more = synchronized(waiting) { waiting.isNotEmpty() }
            output.write(if (more) 1 else 0)
            output.flush()
            if (more) return
            Thread.sleep(100)
        }
    }

    private fun answer(request: Int, input: DataInputStream, output: DataOutputStream) = synchronized(waiting) {
        when (request) {
            1 -> {
                repeat(input.readInt()) {
                    val isText = input.readUnsignedByte() == 1
                    val name = input.text()
                    input.readLong()
                    val bytes = ByteArrayOutputStream()
                    while (true) {
                        val length = input.readInt()
                        if (length == 0) break
                        bytes.write(input.bytes(length))
                    }
                    received += Item(name, isText, bytes.toByteArray())
                    output.write(1)
                    output.flush()
                }
                output.write(0)
            }
            2 -> {
                output.writeLong(1)
                output.writeInt(waiting.size)
                for ((id, item) in waiting) {
                    output.write(id.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
                    output.write(if (item.isText) 1 else 0)
                    output.text(item.name)
                    output.writeLong(item.size)
                }
            }
            3 -> {
                val item = waiting.getValue(input.id())
                output.write(1)
                output.writeInt(item.bytes.size)
                output.write(item.bytes)
                output.writeInt(0)
                output.write(1)
            }
            4 -> {
                waiting.remove(input.id())
                output.write(1)
            }
            else -> throw IOException("This stand-in doesn't know request $request.")
        }
        output.flush()
    }

    private fun mac(role: String, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(code.filter(Char::isLetterOrDigit).toByteArray(), "HmacSHA256"))
        update(role.toByteArray())
        parts.forEach(::update)
        doFinal()
    }

    private fun DataInputStream.bytes(count: Int) = ByteArray(count).also(::readFully)
    private fun DataInputStream.text() = String(bytes(readUnsignedShort()))
    private fun DataInputStream.id() = bytes(16).joinToString("") { "%02x".format(it) }
    private fun DataOutputStream.text(s: String) = s.toByteArray().let {
        writeShort(it.size)
        write(it)
    }

    override fun close() {
        server.close()
        keys.deleteEntry(key)
    }
}
