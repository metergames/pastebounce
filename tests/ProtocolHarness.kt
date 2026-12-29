// End-to-end check: the phone app's real PcClient against the real PC app, both directions, on Windows.
//
//   dotnet build windows -c Release
//   cd android
//   gradlew.bat :transfer-test:run
//
// It starts its own copy of the PC app with its own settings, so a copy you use yourself is left alone.
// It does replace what is on your clipboard.
//
// With "--older <first PasteBounce.exe> <second PasteBounce.exe>" it only checks what has to keep working between
// versions: this phone code with the first one, which is then updated to the second one. Later versions run this too,
// from the tag of an older release, so these arguments have to stay. See .github/try-older-versions.sh.

import com.metergames.pastebounce.Outcome
import com.metergames.pastebounce.PcClient
import com.metergames.pastebounce.PcProblemException
import com.sun.net.httpserver.HttpServer
import java.awt.Color
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.system.exitProcess

private const val PHONE_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
private const val PHONE_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
private const val NAME_A = "Marker Phone A"
private const val NAME_B = "Marker Phone B"
private const val SECRET = "MARKER-the-quick-brown-fox-0123456789"

private var failures = 0

private fun check(name: String, expected: Any?, action: () -> Any?) {
    val start = System.nanoTime()
    var trace: Throwable? = null
    val actual = try { action() } catch (e: Throwable) { trace = e; e.javaClass.simpleName }
    val ok = actual == expected
    if (!ok) failures++
    println("%-4s %-44s %s (%d ms)".format(if (ok) "ok" else "FAIL", name, if (ok) actual else "$actual, expected $expected", (System.nanoTime() - start) / 1_000_000))
    if (!ok) trace?.printStackTrace(System.out)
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

/** A copy of the PC app that belongs to this test. */
private class PcApp(private var exe: String) {
    val dir: File = Files.createTempDirectory("pastebounce-test").toFile()
    val received = File(dir, "received")
    val port = ServerSocket(0).use { it.localPort }
    val code: String
    private var process: Process

    init {
        File(dir, "settings.ini").writeText("port=$port\r\nfolder=$received\r\n")
        process = listen()
        code = File(dir, "settings.ini").readLines().first { it.startsWith("code=") }.removePrefix("code=")
    }

    private fun listen(): Process {
        val started = start("--startup")
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) {
            try { Socket("127.0.0.1", port).close(); break } catch (e: IOException) {
                if (System.nanoTime() > until) throw IOException("The PC app didn't start listening.", e)
                Thread.sleep(100)
            }
        }
        return started
    }

    /** Goes on with another version of the app and the same settings, like an update does. */
    fun updateTo(newer: String) {
        launch("--quit")
        process.waitFor(20, TimeUnit.SECONDS)
        exe = newer
        process = listen()
    }

    private fun start(vararg args: String): Process = ProcessBuilder(exe, *args).apply { environment()["PASTEBOUNCE_CONFIG"] = dir.path }.start()

    /** A second launch, like Explorer does it. Returns the exit code. */
    fun launch(vararg args: String): Int = start(*args).run {
        if (!waitFor(20, TimeUnit.SECONDS)) { destroyForcibly(); -1 } else exitValue()
    }

    /** An encrypted connection without the rest of the phone app. */
    fun encrypted(): SSLSocket = SSLContext.getInstance("TLS").apply { init(null, arrayOf(Anyone), null) }.socketFactory.createSocket("127.0.0.1", port) as SSLSocket

    /** What the app keeps for itself, in MB. */
    fun memory(): Long = ProcessBuilder("powershell", "-NoProfile", "-Command", "(Get-Process -Id ${process.pid()}).PrivateMemorySize64")
        .start().inputStream.bufferedReader().readText().trim().toLong() / 1_000_000

    /** For the check that runs in a process of its own. */
    fun answer(vararg args: String): String = start(*args).run { inputStream.bufferedReader().readText().also { waitFor() } }

    fun send(vararg files: File) = launch("--send", *files.map { it.path }.toTypedArray())

    fun stop() {
        launch("--quit")
        // The PC app keeps its private key in Windows, not in its folder, so it has to be cleared away separately.
        File(dir, "settings.ini").readLines().firstOrNull { it.startsWith("key=") }?.let {
            ProcessBuilder("certutil", "-user", "-csp", "Microsoft Software Key Storage Provider", "-delkey", it.substringAfter("="))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor()
        }
        Thread.sleep(1000)
        dir.deleteRecursively()
    }
}

/** Stands in for the download page on GitHub. */
private class Shop : AutoCloseable {
    val files = ConcurrentHashMap<String, ByteArray>()
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { request ->
            val file = files[request.requestURI.path.removePrefix("/")]
            request.sendResponseHeaders(if (file == null) 404 else 200, file?.size?.toLong() ?: -1)
            request.responseBody.use { if (file != null) it.write(file) }
        }
        start()
    }
    val address = "http://127.0.0.1:${server.address.port}/"
    val key: String = Base64.getEncoder().encodeToString((keys.public as RSAPublicKey).modulus.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())

    /** The same three lines as .github/sign-update.sh. */
    fun offer(version: String, program: ByteArray, signedVersion: String = version) {
        val hash = MessageDigest.getInstance("SHA-256").digest(program).joinToString("") { "%02x".format(it) }
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update("pastebounce-windows.exe\n$signedVersion\n$hash\n".toByteArray())
            Base64.getEncoder().encodeToString(sign())
        }
        files["update.txt"] = "$version\n$hash\n$signature\n".toByteArray()
        files["pastebounce-windows.exe"] = program
    }

    override fun close() = server.stop(0)
}

/** Sits between the two, like someone on the same Wi-Fi with a packet capture running. */
private class Tap(private val target: Int) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port = server.localPort
    val seen = ByteArrayOutputStream()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val phone = try { server.accept() } catch (_: IOException) { break }
                val pc = Socket("127.0.0.1", target)
                copy(phone, pc)
                copy(pc, phone)
            }
        }
    }

    private fun copy(from: Socket, to: Socket) = thread(isDaemon = true) {
        val buffer = ByteArray(65536)
        try {
            while (true) {
                val n = from.getInputStream().read(buffer)
                if (n < 0) break
                synchronized(seen) { seen.write(buffer, 0, n) }
                to.getOutputStream().write(buffer, 0, n)
            }
        } catch (_: IOException) {
        } finally {
            from.close()
            to.close()
        }
    }

    fun contains(marker: String): Boolean = synchronized(seen) {
        val all = seen.toString(Charsets.ISO_8859_1)
        listOf(Charsets.UTF_8, Charsets.UTF_16LE).any { marker.toByteArray(it).toString(Charsets.ISO_8859_1) in all }
    }

    override fun close() = server.close()
}

private object Anyone : X509TrustManager {
    override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>?, authType: String?) = Unit
    override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
}

/** Someone in the middle who shows the phone a certificate of their own and passes on everything else. */
private class Impostor(private val target: Int, private val lie: Boolean, private val newest: Int? = null, private val oldest: Int? = null) : AutoCloseable {
    private val context: SSLContext
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port = server.localPort

    init {
        val store = Files.createTempDirectory("impostor").resolve("own.p12").toFile()
        val password = "test-only"
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val made = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "own", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=PasteBounce",
            "-validity", "30", "-storetype", "PKCS12", "-keystore", store.path, "-storepass", password
        ).redirectErrorStream(true).start()
        val says = made.inputStream.bufferedReader().readText()
        check(made.waitFor() == 0) { says }
        val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, password.toCharArray()) } }
        store.parentFile.deleteRecursively()
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password.toCharArray()) }.keyManagers
        context = SSLContext.getInstance("TLS").apply { init(managers, arrayOf(Anyone), null) }
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val phone = try { server.accept() } catch (_: IOException) { break }
                thread(isDaemon = true) { runCatching { serve(phone) } }
            }
        }
    }

    private fun serve(raw: Socket) {
        val phone = context.socketFactory.createSocket(raw, null, raw.port, true) as SSLSocket
        phone.useClientMode = false
        val pc = context.socketFactory.createSocket("127.0.0.1", target) as SSLSocket
        // Greets like the real PC, or like another version of it.
        val greeting = pc.inputStream.readNBytes(22)
        newest?.let { greeting[4] = it.toByte() }
        oldest?.let { greeting[5] = it.toByte() }
        phone.outputStream.write(greeting)
        if (lie) {
            // Claims that the code was right.
            phone.inputStream.readNBytes(50)
            phone.outputStream.write(byteArrayOf(1) + ByteArray(32) + byteArrayOf(0, 2) + "PC".toByteArray())
            return
        }
        thread(isDaemon = true) { runCatching { phone.inputStream.copyTo(pc.outputStream) } }
        runCatching { pc.inputStream.copyTo(phone.outputStream) }
        phone.close()
    }

    override fun close() = server.close()
}

fun main(args: Array<String>) {
    System.setOut(PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8))
    val older = args.firstOrNull() == "--older"
    val exes = args.drop(if (older) 1 else 0)
    if (exes.size != (if (older) 2 else 1) || !exes.all { File(it).isFile }) {
        println("Usage: <path to PasteBounce.exe>, or --older <first> <second>. Build it first.")
        exitProcess(2)
    }
    val pc = PcApp(exes[0])
    val work = Files.createTempDirectory("pastebounce-files").toFile()
    try {
        if (older) older(pc, exes[1], work) else run(pc, work)
    } finally {
        pc.stop()
        work.deleteRecursively()
    }
    println(if (failures == 0) "\nAll passed." else "\n$failures failed.")
    exitProcess(if (failures == 0) 0 else 1)
}

private const val HOST = "127.0.0.1"

private fun connect(pc: PcApp, code: String = pc.code, port: Int = pc.port, id: String = PHONE_A, name: String = NAME_A) =
    PcClient(HOST, port, code, id, name).also { try { it.connect(5000) } catch (e: IOException) { it.close(); throw e } }

private fun send(pc: PcApp, vararg files: Pair<String, ByteArray>): Outcome = connect(pc).use { c ->
    c.begin(files.size)
    for ((name, bytes) in files) c.sendFile(name, bytes.size.toLong(), bytes.inputStream()) {}
    c.finish()
}

private fun sendText(pc: PcApp, text: String): Outcome = connect(pc).use { it.begin(1); it.sendText(text); it.finish() }

/** Collects like the phone does: save, then confirm. */
private fun collect(c: PcClient): Map<String, ByteArray> = c.list().items.associate { item ->
    val bytes = ByteArrayOutputStream().also { c.get(item.id, it) {} }.toByteArray()
    c.done(item.id)
    (if (item.isText) "(text)" else item.name) to bytes
}

private fun picture(width: Int, height: Int): ByteArray = ByteArrayOutputStream().also {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    image.createGraphics().apply { color = Color(37, 99, 235); fillRect(0, 0, width, height); dispose() }
    ImageIO.write(image, "png", it)
}.toByteArray()

/** Everything that two versions of the apps can do together, no matter which of the two was updated first. */
private fun older(pc: PcApp, newer: String, work: File) {
    fun file(name: String, text: String) = File(work, name).apply { writeText(text) }

    fun everything(round: String) {
        check("connect", true) { connect(pc).use { it.pcName.isNotEmpty() } }
        check("the wrong code is refused", "WrongCodeException") { connect(pc, code = "AAAA-AAAA-AAAA-AAAA") }
        check("text", Outcome.TEXT_COPIED) { sendText(pc, "Text $round") }
        check("a picture", Outcome.IMAGE_COPIED) { send(pc, "Picture.png" to picture(1080, 2400)) }
        check("two files", Outcome.FILES_COPIED) { send(pc, "$round-1.txt" to "one".toByteArray(), "$round-2.txt" to "two".toByteArray()) }
        check("they arrived unchanged", listOf("one", "two")) { listOf("$round-1.txt", "$round-2.txt").map { File(pc.received, it).readText() } }
        check("the phone hears about something new", mapOf("$round.txt" to "for the phone")) {
            connect(pc).use { c ->
                val revision = c.list().revision
                val heard = CompletableFuture.runAsync { c.waitForChange(revision) }
                pc.send(file("$round.txt", "for the phone"))
                heard.get(5, TimeUnit.SECONDS)
                collect(c).mapValues { it.value.decodeToString() }
            }
        }
        check("and collects it only once", 0) { connect(pc).use { it.list().items.size } }
    }

    println("\nWith the first PC app")
    everything("before")
    check("something is left waiting", 0) { pc.send(file("left.txt", "still here")) }

    println("\nAfter updating the PC app")
    check("the PC app starts with the old settings", Unit) { pc.updateTo(newer) }
    check("the phone is still paired, and nothing is lost", "still here") { connect(pc).use { collect(it)["left.txt"]?.decodeToString() } }
    everything("after")
}

private fun run(pc: PcApp, work: File) {
    fun connect(code: String = pc.code, port: Int = pc.port, id: String = PHONE_A, name: String = NAME_A) = connect(pc, code, port, id, name)
    fun send(vararg files: Pair<String, ByteArray>) = send(pc, *files)

    /** Everything the PC answers to someone who doesn't use TLS, until it hangs up or two seconds have passed. */
    fun unencrypted(hello: ByteArray): ByteArray = Socket(HOST, pc.port).use { s ->
        s.soTimeout = 2000
        s.getOutputStream().write(hello)
        val heard = ByteArrayOutputStream()
        try { s.getInputStream().copyTo(heard) } catch (_: IOException) { }
        heard.toByteArray()
    }

    fun file(name: String, bytes: ByteArray) = File(work, name).apply { parentFile.mkdirs(); writeBytes(bytes) }
    fun clipboard(flavor: DataFlavor): Any? = Toolkit.getDefaultToolkit().systemClipboard.getData(flavor)

    val png = picture(1080, 2400)
    val text = "hello".toByteArray()

    println("Pairing")
    check("connect", true) { connect().use { it.pcName.isNotEmpty() } }
    check("code without dashes, lowercase", true) { connect(pc.code.lowercase().replace("-", "")).use { it.pcName.isNotEmpty() } }
    check("wrong code is refused", "WrongCodeException") { connect("AAAA-BBBB-CCCC-DDDD") }

    println("\nPhone to PC")
    check("several files", Outcome.FILES_COPIED) { send("a.png" to png, "é notes.txt" to text, "empty.bin" to ByteArray(0)) }
    check("they arrived unchanged", true) {
        File(pc.received, "a.png").readBytes().contentEquals(png) && File(pc.received, "é notes.txt").readText() == "hello" && File(pc.received, "empty.bin").length() == 0L
    }
    check("not really a picture", Outcome.FILES_COPIED) { send("broken.png" to text) }
    check("names that try to escape", Outcome.FILES_COPIED) {
        send("..\\..\\evil.txt" to text, "../../CON.txt" to text, "C:\\Windows\\a:b.txt" to text, "..." to text, "n".repeat(400) + ".pdf" to text)
    }
    check("they stayed in the folder", listOf("_CON.txt", "a_b.txt", "evil.txt", "file")) {
        listOf("_CON.txt", "a_b.txt", "evil.txt", "file").filter { File(pc.received, it).isFile }
    }
    check("200 MB", Outcome.FILES_COPIED) { connect().use { it.begin(1); it.sendFile("big.bin", 200_000_000, Endless(200_000_000, false)) {}; it.finish() } }
    check("unknown size", Outcome.FILES_COPIED) { connect().use { it.begin(1); it.sendFile("unknown.bin", -1, Endless(300_000, false)) {}; it.finish() } }
    check("phone drops on the 2nd of 2", "IOException") {
        connect().use { it.begin(2); it.sendFile("kept.txt", 5, text.inputStream()) {}; it.sendFile("lost.bin", 9_000_000, Endless(200_000, true)) {} }
    }
    Thread.sleep(500)
    check("the 1st was kept, no half file is left", true) {
        File(pc.received, "kept.txt").isFile && pc.received.list()!!.none { it.startsWith("lost") || it.endsWith(".part") }
    }
    check("text", Outcome.TEXT_COPIED) { connect().use { it.begin(1); it.sendText("https://example.com/é ✓ 日本"); it.finish() } }
    check("it is on the clipboard", "https://example.com/é ✓ 日本") { clipboard(DataFlavor.stringFlavor) }
    check("one screenshot", Outcome.IMAGE_COPIED) { send("Screenshot.png" to png) }
    check("it is on the clipboard as a picture only", "1080x2400, no file") {
        val picture = clipboard(DataFlavor.imageFlavor) as BufferedImage
        val asFile = Toolkit.getDefaultToolkit().systemClipboard.isDataFlavorAvailable(DataFlavor.javaFileListFlavor)
        "${picture.width}x${picture.height}, ${if (asFile) "also a file" else "no file"}"
    }
    Thread.sleep(7000)
    // Fine grain, like a real photo. A plain colour would compress to nothing and hide the problem.
    val grain = Random(1)
    val photo = BufferedImage(3000, 4000, BufferedImage.TYPE_INT_RGB).apply {
        for (y in 0 until height) for (x in 0 until width) setRGB(x, y, 0x406080 + (grain.nextInt() and 0x070707))
    }.let { image -> ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray() }
    val before = pc.memory()
    check("a photo of 12 megapixels", Outcome.IMAGE_COPIED) { send("Photo.png" to photo) }
    val busy = pc.memory()
    Thread.sleep(7000)
    val after = pc.memory()
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection("something else"), null)
    Thread.sleep(2000)
    val replaced = pc.memory()
    println("     memory in MB: $before before, $busy right after, $after a few seconds later, $replaced after copying something else")
    // Windows leaves a copied picture in the program that copied it: 3 bytes per pixel, and the PNG file.
    check("only the picture itself is kept", true) { after < before + 36 + photo.size / 1_000_000 + 15 }
    check("until something else is copied", true) { replaced < before + 15 }

    println("\nNames that are already taken")
    fun inFolder(stem: String): Map<String, String> {
        val found = pc.received.listFiles()!!.filter { it.name.startsWith(stem, ignoreCase = true) }
        return found.associate { it.name to if (it.isFile) it.readText() else "(folder)" }
    }
    val allFour = mapOf("same.txt" to "was here", "same (2).txt" to "first", "same (3).txt" to "second", "SAME (4).TXT" to "third")
    check("what is already there stays the way it is", allFour) {
        File(pc.received, "same.txt").writeText("was here")
        send("same.txt" to "first".toByteArray(), "same.txt" to "second".toByteArray(), "SAME.TXT" to "third".toByteArray())
        inFolder("same")
    }
    check("also if it's open in another program", mapOf("open.txt" to "", "open (2).txt" to "new")) {
        File(pc.received, "open.txt").outputStream().use { send("open.txt" to "new".toByteArray()) }
        inFolder("open")
    }
    check("also if it's a folder", mapOf("folder.txt" to "(folder)", "folder (2).txt" to "new")) {
        File(pc.received, "folder.txt").mkdirs()
        send("folder.txt" to "new".toByteArray())
        inFolder("folder")
    }
    check("100 times the same name", (0 until 100).map { "$it" }.toSet()) {
        send(*Array(100) { "often.txt" to "$it".toByteArray() })
        inFolder("often").values.toSet()
    }

    println("\nPC to phone")
    check("nothing is waiting", 0) { connect().use { it.list().items.size } }
    check("one file through Send to", 0) { pc.send(file("report é.pdf", text)) }
    check("it is collected unchanged", "hello") { connect().use { collect(it)["report é.pdf"]?.decodeToString() } }
    check("and only once", 0) { connect().use { it.list().items.size } }
    check("the same file again, because it was sent again", "hello") { pc.send(File(work, "report é.pdf")); connect().use { collect(it)["report é.pdf"]?.decodeToString() } }
    val several = listOf(file("1.png", png), file("2.txt", text), file("empty.txt", ByteArray(0)))
    check("several files", 0) { pc.send(*several.toTypedArray()) }
    check("all are collected unchanged", true) { connect().use { c -> collect(c).let { got -> got.size == 3 && several.all { got[it.name]!!.contentEquals(it.readBytes()) } } } }
    val big = file("big.bin", ByteArray(50_000_000) { (it * 31).toByte() })
    check("50 MB", true) { pc.send(big); connect().use { collect(it)["big.bin"]!!.contentEquals(big.readBytes()) } }
    check("text from the clipboard", SECRET) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(SECRET), null)
        pc.launch("--send-clipboard")
        connect().use { collect(it)["(text)"]?.decodeToString() }
    }
    check("a picture from the clipboard", "1080x2400") {
        send("Screenshot.png" to png)
        pc.launch("--send-clipboard")
        connect().use { ImageIO.read(collect(it).entries.single { e -> e.key.endsWith(".png") }.value.inputStream()) }.let { "${it.width}x${it.height}" }
    }
    check("our copy of that picture is gone", 0) { File(pc.dir, "pictures").list()?.size ?: 0 }
    check("sending and collecting in one connection", listOf("2.txt")) {
        pc.send(several[1])
        connect().use { c -> c.begin(1); c.sendFile("up.txt", 5, text.inputStream()) {}; c.finish(); collect(c).keys.toList() }
    }
    check("a folder is turned down", 1) { pc.send(work) }

    println("\nNothing gets lost or doubled")
    check("connection drops halfway", "IOException") {
        pc.send(big)
        connect().use { c ->
            c.get(
                c.list().items.single().id,
                object : OutputStream() {
                    override fun write(b: Int) = Unit
                    override fun write(b: ByteArray, off: Int, len: Int) = Unit
                }
            ) { if (it > 1_000_000) throw IOException("dropped") }
        }
    }
    check("the next try gets it whole", true) { connect().use { collect(it)["big.bin"]!!.contentEquals(big.readBytes()) } }
    check("saved, but the confirmation is lost", 1) {
        pc.send(several[1])
        connect().use { c -> c.get(c.list().items.single().id, ByteArrayOutputStream()) {} }
        connect().use { it.list().items.size }
    }
    check("the phone confirms it later", 0) { connect().use { c -> c.done(c.list().items.single().id); c.list().items.size } }
    check("confirming twice does no harm", 0) {
        pc.send(several[1])
        connect().use { c -> val id = c.list().items.single().id; c.done(id); c.done(id); c.list().items.size }
    }
    check("an ID that isn't on the list", "PcProblemException") { connect().use { it.get("c".repeat(32), ByteArrayOutputStream()) {} } }
    check("the connection survives that", 0) {
        connect().use { c -> try { c.get("c".repeat(32), ByteArrayOutputStream()) {} } catch (_: PcProblemException) { }; c.list().items.size }
    }
    check("a file that changed is not sent", "\"changing.txt\" was changed on the PC after it was added. Add it again there.") {
        val f = file("changing.txt", text)
        pc.send(f)
        f.writeText("something else")
        connect().use { c -> try { c.get(c.list().items.single().id, ByteArrayOutputStream()) {} } catch (e: PcProblemException) { e.message } }
    }
    check("a file that was deleted is not sent", "\"gone.txt\" was moved or deleted on the PC. Add it again there.") {
        val f = file("gone.txt", text)
        pc.send(f)
        f.delete()
        connect().use { c -> try { c.get(c.list().items.single().id, ByteArrayOutputStream()) {} } catch (e: PcProblemException) { e.message } }
    }

    println("\nWaiting for something to arrive")
    check("the phone hears about it right away", listOf("2.txt")) {
        connect().use { c ->
            val revision = c.list().revision
            val heard = CompletableFuture.supplyAsync { c.waitForChange(revision); System.nanoTime() }
            Thread.sleep(700)
            check(!heard.isDone) { "It didn't wait." }
            pc.send(several[1])
            heard.get(3, TimeUnit.SECONDS)
            collect(c).keys.toList()
        }
    }
    check("a newer connection takes over", true) {
        val old = connect()
        val revision = old.list().revision
        val ended = CompletableFuture.supplyAsync { runCatching { old.waitForChange(revision) }.isFailure }
        Thread.sleep(300)
        connect().use { c ->
            val waiting = CompletableFuture.supplyAsync { runCatching { c.waitForChange(revision) }.isSuccess }
            ended.get(5, TimeUnit.SECONDS).also { pc.send(several[1]) } && waiting.get(5, TimeUnit.SECONDS)
        }.also { old.close() }
    }
    connect().use(::collect)

    println("\nTwo phones")
    check("a second phone is set up", true) { connect(id = PHONE_B, name = NAME_B).use { it.pcName.isNotEmpty() } }
    check("something for phone B only", 0) { pc.launch("--send", "--phone", NAME_B, several[1].path) }
    check("phone A doesn't see it", 0) { connect().use { it.list().items.size } }
    check("phone A can't take it by its ID", "PcProblemException") {
        val id = connect(id = PHONE_B, name = NAME_B).use { it.list().items.single().id }
        connect().use { it.get(id, ByteArrayOutputStream()) {} }
    }
    check("phone B gets it", listOf("2.txt")) { connect(id = PHONE_B, name = NAME_B).use { collect(it).keys.toList() } }
    check("a phone that doesn't exist", 1) { pc.launch("--send", "--phone", "Nobody", several[1].path) }

    println("\nEncryption")
    check("without encryption, the PC says nothing", 0) { unencrypted(ByteArray(0)).size }
    check("an unencrypted hello is turned away", false) { "PBNC" in unencrypted("PBNC".toByteArray() + ByteArray(48)).toString(Charsets.ISO_8859_1) }
    check("junk is turned away", false) { "PBNC" in unencrypted(ByteArray(200)).toString(Charsets.ISO_8859_1) }
    check("a swapped certificate: the PC refuses", "WrongCodeException") { Impostor(pc.port, lie = false).use { connect(port = it.port) } }
    check("a swapped certificate: the phone refuses", "NotPasteBounceException") { Impostor(pc.port, lie = true).use { connect(port = it.port) } }
    Tap(pc.port).use { tap ->
        check("both ways through a packet capture", "$SECRET-down") {
            pc.launch("--send", "--phone", NAME_A, file("$SECRET-down.txt", "$SECRET-down".toByteArray()).path)
            connect(port = tap.port).use { c ->
                c.begin(2)
                c.sendFile("$SECRET-up.txt", SECRET.length.toLong(), SECRET.byteInputStream()) {}
                c.sendText(SECRET)
                c.finish()
                collect(c)["$SECRET-down.txt"]?.decodeToString()
            }
        }
        check("the capture did see that traffic", true) { Thread.sleep(200); tap.seen.size() > 1500 }
        val computer = System.getenv("COMPUTERNAME") ?: "?"
        check("nothing readable is in it", emptyList<String>()) {
            listOf("MARKER", "quick-brown", "PBNC", NAME_A, computer, pc.code).filter(tap::contains)
                .map { if (it == pc.code) "(the pairing code)" else it }
        }
        // Makes sure that the search itself works.
        check("the search would have found it", true) {
            Tap(ServerSocket(0).also { s -> thread(isDaemon = true) { s.accept().getInputStream().readBytes() } }.localPort).use { plain ->
                Socket(HOST, plain.port).use { it.getOutputStream().write("x$SECRET".toByteArray()); Thread.sleep(300) }
                plain.contains("MARKER")
            }
        }
    }

    println("\nOther versions")
    fun greetedBy(newest: Int, oldest: Int) = Impostor(pc.port, lie = false, newest, oldest).use { connect(port = it.port) }
    check("a PC app that is too old", "PcTooOldException") { greetedBy(newest = 2, oldest = 1) }
    check("a PC app that has left this phone behind", "PhoneTooOldException") { greetedBy(newest = 200, oldest = 200) }
    check("a newer PC app that still knows this one", "WrongCodeException") { greetedBy(newest = 200, oldest = 3) } // Got as far as the code.

    /** What the PC app says to a phone with these versions and a wrong code: 2, or nothing at all if it hangs up before that. */
    fun answerTo(newest: Int, oldest: Int): Int = pc.encrypted().use { phone ->
        phone.inputStream.readNBytes(22)
        phone.outputStream.write(byteArrayOf(newest.toByte(), oldest.toByte()) + ByteArray(48))
        phone.inputStream.read()
    }
    check("a phone app that is too old", -1) { answerTo(newest = 2, oldest = 1) }
    check("a phone app that has left this PC behind", -1) { answerTo(newest = 200, oldest = 200) }
    check("a newer phone app that still knows this one", 2) { answerTo(newest = 200, oldest = 3) }

    println("\nUpdates")
    Shop().use { shop ->
        val waiting = File(pc.dir, "update/pastebounce-windows.exe")
        fun look() = pc.answer("--check-for-update", shop.address, shop.key)
        check("nothing has been published yet", "No version has been published yet.") { look() }
        shop.offer("0.0.1", "same".toByteArray())
        check("the same version", "latest") { look() }
        shop.offer("9.0.0", "newer".toByteArray())
        check("a newer version is downloaded", "ready 9.0.0, newer") { look() + ", " + waiting.readText() }
        shop.files["pastebounce-windows.exe"] = "other".toByteArray()
        waiting.delete()
        check("a damaged one is not", "The download was damaged. Try again later., not kept") { look() + if (waiting.exists()) ", kept" else ", not kept" }
        shop.offer("9.0.1", "newer".toByteArray(), signedVersion = "0.0.1")
        check("a wrong signature is refused", "The update isn't signed by PasteBounce, so it was ignored.") { look() }
        shop.offer("9.0.2", "newer".toByteArray())
        check("a signature from someone else is refused", "The update isn't signed by PasteBounce, so it was ignored.") {
            Shop().use { other -> pc.answer("--check-for-update", shop.address, other.key) }
        }
        shop.offer("0.0.1", "same".toByteArray())
        check("what is left over is cleared away", "latest, gone") { look() + if (waiting.exists()) ", still there" else ", gone" }
    }

    println("\nStaying available")
    check("still works after 20 idle clients", true) {
        List(20) { Socket(HOST, pc.port) }.forEach { it.close() }
        Thread.sleep(500)
        connect().use { it.pcName.isNotEmpty() }
    }
    check("nothing private in the log", emptyList<String>()) {
        val log = File(pc.dir, "log.txt").takeIf { it.exists() }?.readText().orEmpty()
        listOf(SECRET, pc.code, "https://example.com").filter { it in log }.map { it.take(6) }
    }
}
