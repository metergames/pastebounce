// End-to-end check: the phone app's real PcClient against a running copy of the PC app.
//
//   kotlinc -include-runtime -d harness.jar tests/ProtocolHarness.kt android/app/src/main/java/com/metergames/pastebounce/PcClient.kt
//   java -Dfile.encoding=UTF-8 -jar harness.jar <pc address> <port> <pairing code>
//
// It writes test files into the PC's receive folder and replaces the clipboard.

import com.metergames.pastebounce.Outcome
import com.metergames.pastebounce.PcClient
import com.metergames.pastebounce.WrongCodeException
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import javax.imageio.ImageIO
import kotlin.system.exitProcess

private var failures = 0

private fun check(name: String, expected: Any?, action: () -> Any?) {
    val start = System.nanoTime()
    val actual = try { action() } catch (e: Throwable) { e.javaClass.simpleName }
    val ok = actual == expected
    if (!ok) failures++
    println("%-4s %-36s %s (%d ms)".format(if (ok) "ok" else "FAIL", name, if (ok) actual else "$actual, expected $expected", (System.nanoTime() - start) / 1_000_000))
}

private class Endless(private val until: Long, private val thenFail: Boolean) : InputStream() {
    private var sent = 0L
    override fun read() = 0
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (sent >= until) { if (thenFail) throw IOException("dropped") else return -1 }
        val n = minOf(len.toLong(), until - sent).toInt()
        sent += n
        return n
    }
}

fun main(args: Array<String>) {
    if (args.size != 3) { println("Usage: <pc address> <port> <pairing code>"); exitProcess(2) }
    val host = args[0]
    val port = args[1].toInt()
    val code = args[2]

    fun connect(c: String = code) = PcClient(host, port, c).also { it.connect(3000) }
    fun send(vararg files: Pair<String, ByteArray>): Outcome = connect().use { pc ->
        pc.begin(files.size)
        for ((name, bytes) in files) pc.sendFile(name, bytes.size.toLong(), bytes.inputStream()) {}
        pc.finish()
    }

    val png = ByteArrayOutputStream().also {
        val image = BufferedImage(1080, 2400, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply { color = Color(37, 99, 235); fillRect(0, 0, 1080, 2400); dispose() }
        ImageIO.write(image, "png", it)
    }.toByteArray()
    val text = "hello".toByteArray()

    check("connection test", Outcome.SAVED_ONLY) { connect().use { it.begin(0); it.finish() } }
    check("code without dashes, lowercase", Outcome.SAVED_ONLY) { connect(code.lowercase().replace("-", "")).use { it.begin(0); it.finish() } }
    check("wrong code is refused", WrongCodeException::class.java.simpleName) { connect("AAAA-BBBB-CCCC-DDDD") }
    check("several files", Outcome.FILES_COPIED) { send("a.png" to png, "é notes.txt" to text, "empty.bin" to ByteArray(0)) }
    check("not really a picture", Outcome.FILES_COPIED) { send("broken.png" to text) }
    check("names that try to escape", Outcome.FILES_COPIED) {
        send("..\\..\\evil.txt" to text, "../../CON.txt" to text, "C:\\Windows\\a:b.txt" to text, "..." to text, "n".repeat(400) + ".pdf" to text)
    }
    check("200 MB", Outcome.FILES_COPIED) { connect().use { it.begin(1); it.sendFile("big.bin", 200_000_000, Endless(200_000_000, false)) {}; it.finish() } }
    check("unknown size", Outcome.FILES_COPIED) { connect().use { it.begin(1); it.sendFile("unknown.bin", -1, Endless(300_000, false)) {}; it.finish() } }
    check("phone drops on the 2nd of 2", IOException::class.java.simpleName) {
        connect().use { it.begin(2); it.sendFile("kept.txt", 5, text.inputStream()) {}; it.sendFile("lost.bin", 9_000_000, Endless(200_000, true)) {} }
    }
    check("junk instead of the protocol", true) {
        Socket(host, port).use { it.getOutputStream().write(ByteArray(200)); it.soTimeout = 5000; it.getInputStream().readBytes().size < 100 }
    }
    check("still works after 20 idle clients", Outcome.SAVED_ONLY) {
        List(20) { Socket(host, port) }.forEach { it.close() }
        Thread.sleep(500)
        connect().use { it.begin(0); it.finish() }
    }
    check("text", Outcome.TEXT_COPIED) { connect().use { it.begin(1); it.sendText("https://example.com/é ✓ 日本"); it.finish() } }
    check("one screenshot", Outcome.IMAGE_COPIED) { send("Screenshot.png" to png) }

    println(if (failures == 0) "\nAll passed. Press Ctrl+V somewhere: a blue phone-shaped picture should appear." else "\n$failures failed.")
    exitProcess(if (failures == 0) 0 else 1)
}
