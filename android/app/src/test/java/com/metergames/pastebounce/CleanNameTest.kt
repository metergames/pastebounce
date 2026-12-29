package com.metergames.pastebounce

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** File names come from the network, so this is where a mistake could do harm. */
class CleanNameTest {
    @Test fun `the time goes before the extension`() {
        val time = LocalDateTime.of(2026, 12, 31, 18, 30, 5, 123_000_000)
        assertEquals("photo 2026-12-31 18.30.05.123.jpg", withTime("photo.jpg", time))
        assertEquals("README 2026-12-31 18.30.05.123", withTime("README", time))
        assertTrue(withTime(cleanName("é".repeat(300) + ".jpg"), time).toByteArray().size < 235)
    }

    @Test fun `ordinary names stay as they are`() {
        for (name in listOf("photo.jpg", "Screenshot 2026-12-28 (2).png", "été à Montréal.pdf", "写真.png", "archive.tar.gz", "no extension")) {
            assertEquals(name, cleanName(name))
        }
    }

    @Test fun `folders are removed`() {
        assertEquals("evil.txt", cleanName("../../evil.txt"))
        assertEquals("evil.txt", cleanName("..\\..\\evil.txt"))
        assertEquals("passwd", cleanName("/etc/passwd"))
        assertEquals("a.txt", cleanName("C:\\Windows\\a.txt"))
    }

    @Test fun `a name is never empty or hidden`() {
        for (name in listOf("", " ", ".", "..", "...", "/", "folder/", "???")) assertEquals("file", cleanName(name))
        assertEquals("nomedia", cleanName(".nomedia"))
        assertEquals("a.txt", cleanName("a.txt. . "))
    }

    @Test fun `characters with a special meaning are replaced`() {
        assertEquals("a_b_c_d.txt", cleanName("a:b*c?d.txt"))
        assertEquals("line_break.txt", cleanName("line\nbreak.txt"))
        // Shown as "invoiceexe.pdf" by programs that follow the hidden "right to left" mark.
        assertEquals("invoice_fdp.exe", cleanName("invoice\u202Efdp.exe"))
    }

    @Test fun `long names are cut but keep their extension`() {
        for (letter in listOf("a", "é", "写", "😀")) {
            val clean = cleanName(letter.repeat(300) + ".jpeg")
            assertTrue(clean, clean.endsWith("$letter.jpeg"))
            assertTrue(clean, clean.toByteArray().size <= 200)
        }
    }
}
