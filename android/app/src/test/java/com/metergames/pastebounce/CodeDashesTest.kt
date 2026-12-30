package com.metergames.pastebounce

import org.junit.Assert.assertEquals
import org.junit.Test

/** In these tests, | is the cursor. */
class CodeDashesTest {
    @Test fun dashesComeByThemselves() {
        assertEquals("ABC|", typing("ABC|"))
        assertEquals("ABCD-|", typing("ABCD|"))
        assertEquals("ABCD-E|", typing("ABCD-E|"))
        assertEquals("ABCD-E|", typing("ABCDE|"))
        assertEquals("ABCD-EFGH-JKMN-PQRS|", typing("ABCD-EFGH-JKMN-PQRS|"))
    }

    @Test fun typingOrPastingItAnotherWayWorksToo() {
        assertEquals("ABCD-|", typing("ABCD--|"))
        assertEquals("AB|", typing("AB-|"))
        assertEquals("ABCD-EFGH-JKMN-PQRS|", typing("ABCDEFGHJKMNPQRS|"))
        assertEquals("ABCD-EFGH-JKMN-PQRS|", typing(" ABCD EFGH JKMN PQRS |"))
    }

    @Test fun erasingGoesPastTheDashes() {
        assertEquals("ABCD|", erasing("ABCD|"))
        assertEquals("ABC|", erasing("ABC|"))
        assertEquals("|", erasing("|"))
        assertEquals("ABCD|-EFGH", erasing("ABCD|EFGH"))
        assertEquals("ABC|E-FGH", erasing("ABC|-EFGH"))
    }

    @Test fun theCursorStaysWhereYouType() {
        assertEquals("ABX|C-DEFG-", typing("ABX|CD-EFG"))
        assertEquals("ABCX-|DEFG-", typing("ABCX|D-EFG"))
    }

    @Test fun aFullCodeTakesNothingMore() {
        assertEquals("ABCD-EFGH-JKMN-PQRS|", typing("ABCD-EFGH-JKMN-PQRSX|"))
        assertEquals("AB|CD-EFGH-JKMN-PQRS", typing("ABX|CD-EFGH-JKMN-PQRS"))
    }

    private fun typing(text: String) = result(text, false)

    private fun erasing(text: String) = result(text, true)

    private fun result(text: String, erasing: Boolean): String {
        val (code, cursor) = CodeDashes.withDashes(text.replace("|", ""), text.indexOf('|'), erasing)
        return code.take(cursor) + "|" + code.drop(cursor)
    }
}
