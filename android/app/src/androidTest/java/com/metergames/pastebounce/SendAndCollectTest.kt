package com.metergames.pastebounce

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("the PC's list to be empty") { synchronized(pc.waiting) { pc.waiting.isEmpty() } }

        val saved = find(name)
        assertEquals("Pictures/PasteBounce/", saved.second)
        assertArrayEquals(picture, context.contentResolver.openInputStream(saved.first)!!.use { it.readBytes() })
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
        sheet.finish()
        waitFor("the window to close") { sheet.isDestroyed }
        val again = open(TransferActivity::class.java, TransferActivity.forJob(context, TransferService.Job.COLLECT))
        waitFor("the second answer") { textOf(again, R.id.title).startsWith("Nothing") }
    }

    @Test fun nothingIsSentWithTheWrongCode() {
        Prefs(context).code = "WRNG-WRNG-WRNG-WRNG"
        share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "secret"))
        Thread.sleep(2000)
        assertTrue(pc.received.isEmpty())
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

    private fun <T : Activity> open(type: Class<T>, intent: Intent): Activity {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(type.name, null, false)
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 10_000)) { "${type.simpleName} didn't open" }
    }

    private fun textOf(activity: Activity, id: Int): String {
        var text = ""
        InstrumentationRegistry.getInstrumentation().runOnMainSync { text = activity.findViewById<TextView>(id).text.toString() }
        return text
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
            assertTrue("Waited 20 seconds for $what", System.nanoTime() < end)
            Thread.sleep(50)
        }
    }

    private companion object {
        const val CODE = "TEST-TEST-TEST-TEST"
    }
}
