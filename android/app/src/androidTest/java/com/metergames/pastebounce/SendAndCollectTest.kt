package com.metergames.pastebounce

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.ByteArrayOutputStream
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Uses the app the way a person would: share something, open the app, and see what arrives.
 *
 * Run it with "gradlew connectedDebugAndroidTest" and an emulator or phone. On a phone, the test clears PasteBounce's settings.
 */
@RunWith(AndroidJUnit4::class)
class SendAndCollectTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val pc = StandInPc(CODE)
    private val made = mutableListOf<Uri>()
    private val opened = mutableListOf<Activity>()

    @Before fun pair() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        Prefs(context).apply {
            host = "127.0.0.1"
            port = pc.port
            code = CODE
            pcName = "Test PC"
            askedNotifications = true
            offeredReceive = true
        }
        Arrivals.takeRecent() // Left over from the test before this one.
    }

    @After fun cleanUp() {
        // Otherwise the next test wouldn't really open them.
        opened.forEach(::close)
        context.stopService(Intent(context, ReceiveService::class.java))
        pc.close()
        made.forEach { context.contentResolver.delete(it, null, null) }
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun sharedTextReachesThePc() {
        share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Hello from the phone, été 😀"))
        waitFor("the text on the PC") { pc.received.size == 1 }
        assertTrue(pc.received[0].isText)
        assertEquals("Hello from the phone, été 😀", String(pc.received[0].bytes))
    }

    @Test fun sharedPicturesReachThePc() {
        val pictures = listOf(picture(Color.RED), picture(Color.BLUE))
        val uris = pictures.mapIndexed { i, bytes -> store("shared-$i.png", bytes) }
        share(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/png").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)))
        waitFor("both pictures on the PC") { pc.received.size == 2 }
        for (i in 0..1) {
            assertEquals("shared-$i.png", pc.received[i].name)
            assertArrayEquals(pictures[i], pc.received[i].bytes)
        }
    }

    @Test fun waitingFilesAreCollectedWhenTheAppOpens() {
        val picture = picture(Color.GREEN)
        val name = "from-pc-${System.nanoTime()}.png"
        synchronized(pc.waiting) { pc.waiting["0123456789abcdef0123456789abcdef"] = StandInPc.Item("../../$name", false, picture) }
        open(MainActivity::class.java, Intent(context, MainActivity::class.java))
        waitFor("the PC's list to be empty") { synchronized(pc.waiting) { pc.waiting.isEmpty() } }

        val saved = find(name)
        assertEquals("Download/PasteBounce/", saved.second)
        assertArrayEquals(picture, context.contentResolver.openInputStream(saved.first)!!.use { it.readBytes() })
    }

    /** Android itself gives up after about 30 files with the same name. */
    @Test fun nothingIsLostWhenManyFilesHaveTheSameName() {
        for (extension in listOf("txt", "png")) {
            val stem = "same-${System.nanoTime()}"
            val contents = List(40) { "number $it" }
            wait("$stem.$extension", contents)
            val sheet = open(TransferActivity::class.java, TransferActivity.forJob(context, TransferService.Job.COLLECT))
            waitFor("all $extension files") { synchronized(pc.waiting) { pc.waiting.isEmpty() } }
            close(sheet)
            assertEquals(contents.toSet(), storedAs(stem).values.toSet())
        }
    }

    @Test fun aFileThatIsAlreadyThereIsNeverReplaced() {
        val stem = "same-${System.nanoTime()}"
        wait("$stem.txt", listOf("first", "second"))
        val sheet = open(TransferActivity::class.java, TransferActivity.forJob(context, TransferService.Job.COLLECT))
        waitFor("both files") { synchronized(pc.waiting) { pc.waiting.isEmpty() } }
        assertEquals(mapOf("$stem.txt" to "first", "$stem (1).txt" to "second"), storedAs(stem))

        // It says which name it got.
        waitFor("the first answer") { textOf(sheet, R.id.title).startsWith("2 ") }
        close(sheet)
        wait("$stem.txt", listOf("third"))
        val again = open(TransferActivity::class.java, TransferActivity.forJob(context, TransferService.Job.COLLECT))
        waitFor("the new name") { textOf(again, R.id.title) == "$stem (2).txt" }
    }

    @Test fun receivingAutomaticallySurvivesManyFilesWithTheSameName() {
        Prefs(context).receiveAutomatically = true
        open(MainActivity::class.java, Intent(context, MainActivity::class.java))
        Thread.sleep(1500)
        val stem = "same-${System.nanoTime()}"
        val contents = List(40) { "number $it" }
        wait("$stem.txt", contents)
        waitFor("all files") { synchronized(pc.waiting) { pc.waiting.isEmpty() } }
        assertEquals(contents.toSet(), storedAs(stem).values.toSet())
    }

    /** Opening the app collects quietly, so a tap on "Get from PC" right after it finds an empty list. */
    @Test fun getFromPcShowsWhatHasJustArrived() {
        synchronized(pc.waiting) { pc.waiting["0123456789abcdef0123456789abcdee"] = StandInPc.Item("Text", true, "from the PC".toByteArray()) }
        val main = open(MainActivity::class.java, Intent(context, MainActivity::class.java))
        waitFor("the PC's list to be empty") { synchronized(pc.waiting) { pc.waiting.isEmpty() } }
        waitFor("the main screen to say so") { textOf(main, R.id.arrivedTitle) == "Text from Test PC" }

        val sheet = open(TransferActivity::class.java, TransferActivity.forJob(context, TransferService.Job.COLLECT))
        waitFor("an answer") { textOf(sheet, R.id.title).let { it == "Text from Test PC" || it.startsWith("Nothing") } }
        assertEquals("Text from Test PC", textOf(sheet, R.id.title))

        // Only once. After that, there really is nothing new.
        close(sheet)
        val again = open(TransferActivity::class.java, TransferActivity.forJob(context, TransferService.Job.COLLECT))
        waitFor("the second answer") { textOf(again, R.id.title).startsWith("Nothing") }
    }

    @Test fun aFileThatDoesNotFitDoesNotHoldUpTheOthers() {
        val stem = "fits-${System.nanoTime()}"
        synchronized(pc.waiting) { pc.waiting["f".repeat(32)] = StandInPc.Item("Movie.mkv", false, ByteArray(0), size = 1L shl 50) }
        wait("$stem.txt", listOf("small"))
        val sheet = open(TransferActivity::class.java, TransferActivity.forJob(context, TransferService.Job.COLLECT))
        waitFor("the small file") { textOf(sheet, R.id.title) == "$stem.txt" }
        assertTrue(textOf(sheet, R.id.detail).endsWith(context.getString(R.string.no_space, "Movie.mkv")))
        assertEquals(setOf("Movie.mkv"), synchronized(pc.waiting) { pc.waiting.values.map { it.name }.toSet() })
        assertEquals(mapOf("$stem.txt" to "small"), storedAs(stem))
    }

    /** Otherwise it would look as if it had been downloaded again. */
    @Test fun whatWasShownIsNotShownAgain() {
        val stem = "shown-${System.nanoTime()}"
        fun tapShows(job: TransferService.Job, title: String) {
            val sheet = open(TransferActivity::class.java, TransferActivity.forJob(context, job))
            waitFor(title) { textOf(sheet, R.id.title).startsWith(title) }
            close(sheet)
        }
        wait("$stem-a.txt", listOf("a"))
        tapShows(TransferService.Job.TEST, "$stem-a.txt")
        wait("$stem-b.txt", listOf("b"))
        tapShows(TransferService.Job.COLLECT, "$stem-b.txt")
        tapShows(TransferService.Job.COLLECT, "Nothing")
        assertEquals(setOf("$stem-a.txt", "$stem-b.txt"), storedAs(stem).keys)
    }

    @Test fun nothingIsSentWithTheWrongCode() {
        Prefs(context).code = "WRNG-WRNG-WRNG-WRNG"
        share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "secret"))
        Thread.sleep(2000)
        assertTrue(pc.received.isEmpty())
    }

    // ---- Text or clipboard ----

    @Test fun copiedTextCanBeChangedBeforeItIsSent() {
        copy(ClipData.newPlainText("", "Copied"))
        val window = write()
        waitFor("the copied text") { textOf(window, R.id.text) == "Copied" }
        onScreen {
            val field = window.findViewById<EditText>(R.id.text)
            assertEquals("Typing has to replace all of it", 0 to 6, field.selectionStart to field.selectionEnd)
            field.text.replace(field.selectionStart, field.selectionEnd, "Something else, été 😀\nand more")
        }
        press(window, R.id.send)
        waitFor("the text on the PC") { pc.received.size == 1 }
        assertTrue(pc.received[0].isText)
        assertEquals("Something else, été 😀\nand more", String(pc.received[0].bytes))
        waitFor("the window to close") { window.isDestroyed }

        // The next time, it starts with the clipboard again.
        val next = write()
        waitFor("the copied text") { textOf(next, R.id.text) == "Copied" }
        assertEquals(1, pc.received.size)
    }

    @Test fun textThatCouldNotBeSentIsStillThere() {
        Prefs(context).code = "WRNG-WRNG-WRNG-WRNG"
        val window = write()
        onScreen { window.findViewById<EditText>(R.id.text).setText("Took a while to write") }
        val progress = opening(TransferActivity::class.java) { press(window, R.id.send) }
        waitFor("the reason") { textOf(progress, R.id.cancel) == context.getString(R.string.close) }
        assertTrue(pc.received.isEmpty())
        close(progress)
        waitFor("the window to come back") { window.hasWindowFocus() && window.window.decorView.visibility == View.VISIBLE }
        assertEquals("Took a while to write", textOf(window, R.id.text))

        Prefs(context).code = CODE
        press(window, R.id.send)
        waitFor("the text on the PC") { pc.received.size == 1 }
        assertEquals("Took a while to write", String(pc.received[0].bytes))
    }

    /** For example to copy something else in another app. */
    @Test fun textIsStillThereAfterLeavingTheApp() {
        copy(ClipData.newPlainText("", "Copied"))
        val main = open(MainActivity::class.java, Intent(context, MainActivity::class.java))
        val window = opening(TextActivity::class.java) { press(main, R.id.writeText) }
        waitFor("the copied text") { textOf(window, R.id.text) == "Copied" }
        onScreen { window.findViewById<EditText>(R.id.text).setText("Half a sen") }
        leave(window)
        comeBack(main, window)

        val again = write()
        assertEquals("Half a sen", textOf(again, R.id.text))
        press(again, R.id.cancel)
        waitFor("the window to close") { again.isDestroyed }
        val fresh = write()
        waitFor("the copied text") { textOf(fresh, R.id.text) == "Copied" }
        assertTrue(pc.received.isEmpty())
    }

    /** Otherwise it would look as if it hadn't been sent. */
    @Test fun textThatWasSentIsGoneAfterLeavingTheApp() {
        copy(ClipData.newPlainText("", "Copied"))
        val main = open(MainActivity::class.java, Intent(context, MainActivity::class.java))
        for (arrivesFirst in listOf(true, false)) {
            val window = opening(TextActivity::class.java) { press(main, R.id.writeText) }
            waitFor("the copied text") { textOf(window, R.id.text) == "Copied" }
            onScreen { window.findViewById<EditText>(R.id.text).setText("Already sent") }
            pc.requests.clear()
            if (arrivesFirst) {
                val progress = opening(TransferActivity::class.java) { press(window, R.id.send) }
                waitFor("the good news") { textOf(progress, R.id.cancel) == context.getString(R.string.close) }
                leave(window)
            } else {
                synchronized(pc.waiting) {
                    opening(TransferActivity::class.java) { press(window, R.id.send) }
                    leave(window)
                }
                waitFor("the phone to know that it arrived") { pc.requests.dropWhile { it != 1 }.contains(2) }
            }
            comeBack(main, window)
        }
        val next = write()
        waitFor("the copied text") { textOf(next, R.id.text) == "Copied" }
        assertEquals(2, pc.received.size)
    }

    @Test fun aCopiedPasswordIsNotShown() {
        val password = ClipData.newPlainText("", "secret")
        password.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        copy(password)
        val window = write()
        Thread.sleep(500)
        assertEquals("", textOf(window, R.id.text))
        onScreen { assertFalse("There is nothing to send", window.findViewById<View>(R.id.send).isEnabled) }
    }

    @Test fun textThatIsTooLongIsNeverCutOff() {
        val window = write()
        onScreen {
            val field = window.findViewById<EditText>(R.id.text)
            field.setText("Short")
            field.selectAll()
            field.text.replace(0, field.length(), "x".repeat(TextActivity.MAX_LENGTH + 1))
            assertEquals("Short", field.text.toString())
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        onScreen {
            val field = window.findViewById<EditText>(R.id.text)
            assertEquals(context.getString(R.string.text_too_long), field.error?.toString())
            field.text.replace(0, field.length(), "x".repeat(TextActivity.MAX_LENGTH))
        }
        press(window, R.id.send)
        waitFor("the text on the PC") { pc.received.size == 1 }
        assertEquals(TextActivity.MAX_LENGTH, pc.received[0].bytes.size)
    }

    // ---- Versions ----

    @Test fun anOldPhoneAppOffersItsUpdate() {
        StandInPc(CODE, newest = 200, oldest = 200).use { newPc ->
            Prefs(context).port = newPc.port
            val sheet = open(TransferActivity::class.java, TransferActivity.forJob(context, TransferService.Job.COLLECT))
            waitFor("the reason") { textOf(sheet, R.id.title) == context.getString(R.string.phone_too_old) }
            assertEquals("Update", textOf(sheet, R.id.action))
            val main = open(MainActivity::class.java, Intent(context, MainActivity::class.java))
            waitFor("the main screen to say so") { textOf(main, R.id.arrivedTitle) == context.getString(R.string.phone_too_old) }
        }
    }

    @Test fun anOldPcAppIsNamed() {
        StandInPc(CODE, newest = 2, oldest = 1).use { oldPc ->
            Prefs(context).port = oldPc.port
            val sheet = open(TransferActivity::class.java, TransferActivity.forJob(context, TransferService.Job.COLLECT))
            waitFor("the reason") { textOf(sheet, R.id.title) == context.getString(R.string.pc_too_old) }
        }
    }

    /** What version 1.0.0 stored on people's phones. If this breaks, an update makes them set up everything again. */
    @Test fun settingsOfTheFirstVersionStillWork() {
        val id = "0123456789abcdef0123456789abcdef"
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear()
            .putString("host", "192.168.1.20").putInt("port", 45821).putString("code", "ABCD-EFGH-JKMN-PQRS").putString("pcName", "DESKTOP").putString("phoneId", id)
            .putBoolean("receiveAutomatically", true).putBoolean("autoVpn", true).putBoolean("vpnOffAfter", false).putBoolean("alwaysSwitchVpn", true)
            .putString("vpnId", "profile").putString("vpnName", "Home").putString("saved", "a,b")
            .commit()
        val prefs = Prefs(context)
        assertTrue(prefs.isSetUp)
        assertEquals("192.168.1.20", prefs.host)
        assertEquals(45821, prefs.port)
        assertEquals("ABCD-EFGH-JKMN-PQRS", prefs.code)
        assertEquals("DESKTOP", prefs.pcName)
        assertEquals(id, prefs.phoneId)
        assertTrue(prefs.receiveAutomatically && prefs.autoVpn && !prefs.vpnOffAfter && prefs.alwaysSwitchVpn)
        assertEquals("profile", prefs.vpnId)
        assertEquals("Home", prefs.vpnName)
        assertTrue(prefs.isSaved("a") && prefs.isSaved("b") && !prefs.isSaved("c"))
    }

    // ---- Helpers ----

    private fun <T : Activity> open(type: Class<T>, intent: Intent): Activity =
        opening(type) { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    private fun <T : Activity> opening(type: Class<T>, start: () -> Unit): Activity {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(type.name, null, false)
        start()
        return checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 10_000)) { "${type.simpleName} didn't open" }.also(opened::add)
    }

    private fun close(activity: Activity) {
        onScreen { activity.finish() }
        waitFor("the window to close") { activity.isDestroyed }
    }

    private fun textOf(activity: Activity, id: Int): String {
        var text = ""
        InstrumentationRegistry.getInstrumentation().runOnMainSync { text = activity.findViewById<TextView>(id).text.toString() }
        return text
    }

    /** Nobody can type before it is in front, and only then does it show the clipboard. */
    private fun write(): Activity = open(TextActivity::class.java, Intent(context, TextActivity::class.java)).also {
        waitFor("the window to be in front") { it.hasWindowFocus() }
    }

    private fun leave(window: Activity) {
        context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val gone = setOf(Stage.STOPPED, Stage.DESTROYED)
        waitFor("the app to be gone") {
            var stage: Stage? = null
            onScreen { stage = ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(window) }
            stage in gone
        }
    }

    private fun comeBack(main: Activity, window: Activity) {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("only the main screen") { window.isDestroyed && main.hasWindowFocus() }
    }

    private fun copy(clip: ClipData) = context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)

    private fun press(activity: Activity, id: Int) = onScreen { activity.findViewById<View>(id).performClick() }

    private fun onScreen(action: () -> Unit) {
        var failure: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { runCatching(action).onFailure { failure = it } }
        failure?.let { throw it }
    }

    private fun share(intent: Intent) = context.startActivity(intent.setClass(context, ShareActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun picture(color: Int): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun store(name: String, bytes: ByteArray): Uri {
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, "image/png")
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        made += uri
        context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        return uri
    }

    private fun wait(name: String, contents: List<String>) = synchronized(pc.waiting) {
        for (content in contents) {
            pc.waiting[UUID.randomUUID().toString().replace("-", "")] = StandInPc.Item(name, false, content.toByteArray())
        }
    }

    /** Names and contents of everything that starts with this. */
    private fun storedAs(stem: String): Map<String, String> {
        val found = mutableMapOf<String, String>()
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        context.contentResolver.query(files, arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME), "${MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("$stem%"), null)!!.use {
            while (it.moveToNext()) {
                val uri = Uri.withAppendedPath(files, it.getString(0))
                made += uri
                found[it.getString(1)] = context.contentResolver.openInputStream(uri)!!.use { file -> String(file.readBytes()) }
            }
        }
        return found
    }

    private fun find(name: String): Pair<Uri, String> {
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(MediaColumns._ID, MediaColumns.RELATIVE_PATH)
        context.contentResolver.query(images, columns, "${MediaColumns.DISPLAY_NAME} = ?", arrayOf(name), null)!!.use {
            assertTrue("$name isn't in the gallery", it.moveToFirst())
            val uri = Uri.withAppendedPath(images, it.getString(0))
            made += uri
            return uri to it.getString(1)
        }
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (!done()) {
            if (System.nanoTime() > end) throw AssertionError("Waited 20 seconds for $what. In front: ${inFront()}")
            Thread.sleep(50)
        }
    }

    /** With a system message or the lock screen in front, the app can't get any further, and that isn't its fault. */
    private fun inFront(): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys window")
        val lines = ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readLines() }
        return lines.firstOrNull { "mCurrentFocus=" in it }?.substringAfter('=') ?: "unknown"
    }

    private companion object {
        const val CODE = "TEST-TEST-TEST-TEST"
    }
}
