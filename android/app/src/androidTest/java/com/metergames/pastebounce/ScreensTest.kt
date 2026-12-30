package com.metergames.pastebounce

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Insets
import android.graphics.Rect
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Nothing someone needs may end up where it can't be seen. */
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private lateinit var screen: MainActivity

    @Before fun open() {
        forgetSettings()
        screen = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        onScreen { findViewById<ScrollView>(R.id.scroll).isSmoothScrollingEnabled = false }
    }

    @After fun close() {
        onScreen { finish() }
        forgetSettings()
    }

    /** Older versions of Android make the whole window smaller, so nothing can go wrong there. */
    @Test fun theKeyboardNeverCoversTheField() {
        assumeTrue(Build.VERSION.SDK_INT >= 35)
        val content = screen.findViewById<View>(android.R.id.content)
        for (id in FIELDS) {
            val keyboard = content.height * 6 / 10 // More than any keyboard takes, so that it also fits small phones.
            pretendKeyboard(content, 0)
            onScreen { findViewById<View>(R.id.scroll).scrollTo(0, 0) }
            onScreen { findViewById<View>(id).requestFocus() }
            pretendKeyboard(content, keyboard)
            onScreen {
                val field = findViewById<EditText>(id)
                val seen = Rect()
                val name = resources.getResourceEntryName(id)
                assertTrue("$name isn't on the screen", field.getGlobalVisibleRect(seen))
                assertEquals("$name is partly covered", field.height, seen.height())
                val place = IntArray(2).also(content::getLocationOnScreen)
                assertTrue("$name is behind the keyboard", seen.bottom <= place[1] + content.height - keyboard)
            }
        }
    }

    @Test fun whatIsMissingIsShownAtItsField() {
        press(R.id.save)
        assertComplaint(R.id.host)
        type(R.id.host, "192.168.1.20")
        type(R.id.port, "99999")
        press(R.id.save)
        assertComplaint(R.id.port)
        type(R.id.port, "45820")
        type(R.id.code, "abcd-efgh")
        press(R.id.save)
        assertComplaint(R.id.code)
        onScreen { assertEquals("ABCD-EFGH-", findViewById<TextView>(R.id.code).text.toString()) }
    }

    /** The way a keyboard does it: one letter after the other, where the cursor is. */
    @Test fun theDashesOfTheCodeComeByThemselves() = onScreen {
        val field = findViewById<EditText>(R.id.code)
        field.requestFocus()
        for (letter in "abcdefghjkmnpqrsx") field.text.insert(field.selectionEnd, letter.toString())
        assertEquals("ABCD-EFGH-JKMN-PQRS", field.text.toString())
        assertEquals("The cursor has to stay at the end", field.length(), field.selectionEnd)
        repeat(13) { field.text.delete(field.selectionEnd - 1, field.selectionEnd) }
        assertEquals("ABC", field.text.toString())
    }

    /** The window that says it worked is still on top then. */
    @Test fun theFirstConnectionShowsWhatToDoNext() {
        val content = screen.findViewById<View>(android.R.id.content)
        onScreen { findViewById<View>(R.id.code).requestFocus() }
        pretendKeyboard(content, content.height * 6 / 10)
        Prefs(context).apply {
            host = "192.168.1.20"
            code = "ABCD-EFGH-JKMN-PQRS"
            pcName = "HOME-PC"
        }
        instrumentation.waitForIdleSync()
        onScreen {
            assertEquals(View.VISIBLE, findViewById<View>(R.id.ready).visibility)
            assertEquals(View.GONE, findViewById<View>(R.id.connection).visibility)
            assertEquals("It has to start at the top", 0, findViewById<View>(R.id.scroll).scrollY)
        }
    }

    /** On a small phone held sideways, with large text, there is more to say than fits. */
    @Test fun aLongMessageLeavesRoomForTheButtons() = onScreen {
        val sheet = layoutInflater.inflate(R.layout.activity_transfer, null)
        val button = sheet.findViewById<View>(R.id.cancel)
        val width = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        sheet.measure(width, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val wanted = button.measuredHeight
        sheet.findViewById<TextView>(R.id.detail).apply {
            text = "A long explanation. ".repeat(100)
            visibility = View.VISIBLE
        }
        val room = sheet.measuredHeight + 40
        sheet.measure(width, View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.AT_MOST))
        sheet.layout(0, 0, sheet.measuredWidth, sheet.measuredHeight)
        assertTrue("The window is too high", sheet.height <= room)
        assertEquals("The button is squashed", wanted, button.height)
        assertTrue("The button is outside", (button.parent as View).bottom <= sheet.height)
    }

    /** Upright and sideways, with the little room that a keyboard leaves. */
    @Test fun aLongTextLeavesRoomForItsButtons() = onScreen {
        for ((screenHeight, roomLeft) in listOf(800 to 220, 320 to 110)) {
            val config = Configuration(resources.configuration).apply {
                screenHeightDp = screenHeight
                fontScale = 1f
            }
            val themed = ContextThemeWrapper(createConfigurationContext(config), R.style.TypingSheetTheme)
            val sheet = FrameLayout(themed)
            LayoutInflater.from(themed).inflate(R.layout.activity_text, sheet)
            val density = resources.displayMetrics.density
            fun layOut(height: Int) {
                val width = (400 * density).toInt()
                sheet.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                sheet.layout(0, 0, width, height)
            }
            val send = sheet.findViewById<View>(R.id.send)
            layOut((2000 * density).toInt())
            val wanted = send.height
            sheet.findViewById<TextView>(R.id.text).text = "A long text. ".repeat(100)
            layOut((roomLeft * density).toInt())
            val place = Rect(0, 0, send.width, send.height).also { sheet.offsetDescendantRectToMyCoords(send, it) }
            assertEquals("The button is squashed", wanted, send.height)
            assertTrue("The button is outside: $place in ${sheet.height}", place.top >= 0 && place.bottom <= sheet.height)
            assertTrue("There is no room to write", sheet.findViewById<View>(R.id.text).height >= 48 * density)
        }
    }

    /** The message is only visible at the field that has the cursor. */
    private fun assertComplaint(id: Int) = onScreen {
        val field = findViewById<EditText>(id)
        assertNotNull(field.error)
        assertTrue("The cursor is somewhere else", field.isFocused)
    }

    private fun pretendKeyboard(content: View, height: Int) {
        val insets = WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, height)).setVisible(WindowInsets.Type.ime(), height > 0).build()
        onScreen { content.dispatchApplyWindowInsets(insets) }
        instrumentation.waitForIdleSync()
    }

    private fun press(id: Int) = onScreen { findViewById<View>(id).performClick() }

    private fun type(id: Int, text: String) = onScreen { findViewById<EditText>(id).setText(text) }

    private fun onScreen(action: MainActivity.() -> Unit) {
        var failure: Throwable? = null
        instrumentation.runOnMainSync { runCatching { screen.action() }.onFailure { failure = it } }
        failure?.let { throw it }
        instrumentation.waitForIdleSync()
    }

    private fun forgetSettings() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private companion object {
        val FIELDS = listOf(R.id.host, R.id.port, R.id.code)
    }
}
