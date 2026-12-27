package com.example

import com.example.core.ContactMatchResult
import com.example.core.ContactMatcher
import com.example.core.DirectPhoneController
import com.example.core.ResolvedContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactResolverTest {

    private fun contact(
        id: String,
        name: String,
        number: String,
        type: String = "Mobile",
        starred: Boolean = false,
        times: Int = 0
    ) = ResolvedContact(
        contactId = id,
        name = name,
        number = number,
        normalizedNumber = ContactMatcher.normalizeNumber(number),
        typeLabel = type,
        starred = starred,
        timesContacted = times
    )

    @Test
    fun devanagariAndRelationAliasesMatch() {
        val list = listOf(
            contact("1", "Mummy", "+91 98765 43210"),
            contact("2", "Papa", "09811122233"),
            contact("3", "राहुल शर्मा", "9988776655")
        )
        val m1 = ContactMatcher.match("मम्मी", list)
        assertTrue(m1 is ContactMatchResult.Exact)
        assertEquals("Mummy", (m1 as ContactMatchResult.Exact).contact.name)

        val m2 = ContactMatcher.match("dad", list)
        assertTrue(m2 is ContactMatchResult.Exact)
        assertEquals("Papa", (m2 as ContactMatchResult.Exact).contact.name)

        val m3 = ContactMatcher.match("sharma rahul", list)
        assertTrue(m3 is ContactMatchResult.Exact)
        assertEquals("राहुल शर्मा", (m3 as ContactMatchResult.Exact).contact.name)
    }

    @Test
    fun duplicatesCollapseAndAmbiguousNamesAskUser() {
        val list = listOf(
            contact("1", "Rahul Verma", "+919876543210", starred = false),
            contact("2", "Rahul Verma", "09876543210", starred = true),
            contact("3", "Rahul Sharma", "9111222333")
        )
        val deduped = ContactMatcher.deduplicate(list)
        assertEquals(2, deduped.size)
        assertTrue(deduped.first { it.name == "Rahul Verma" }.starred)

        val ambig = ContactMatcher.match("Rahul", list)
        assertTrue(ambig is ContactMatchResult.Ambiguous)
        assertEquals(2, (ambig as ContactMatchResult.Ambiguous).candidates.size)
    }

    @Test
    fun numberNormalizationAndSpokenDigitsWork() {
        assertEquals("9876543210", ContactMatcher.normalizeNumber("+91 98765-43210"))
        assertEquals("9876543210", ContactMatcher.normalizeNumber("09876543210"))
        assertEquals("112", ContactMatcher.normalizeNumber("112"))
        assertEquals("98765", ContactMatcher.parseSpokenPhoneNumber("nau aath saat chhe paanch"))
        assertEquals("100", ContactMatcher.parseSpokenPhoneNumber("one zero zero"))
    }

    @Test
    fun emergencyBypassesAndInternationalOrPremiumAlwaysConfirm() {
        listOf("112", "100", "101", "102", "108").forEach { em ->
            assertTrue(ContactMatcher.isEmergencyNumber(em))
            assertFalse(DirectPhoneController.needsCallConfirmation(em, isKnownContact = false, confirmMode = "ALWAYS"))
        }

        listOf("+14155551234", "+442079460958", "0014155551234", "1900123456", "9001234567").forEach { intl ->
            assertTrue("Expected intl/premium: $intl", ContactMatcher.isInternationalOrPremium(intl))
            assertTrue(DirectPhoneController.needsCallConfirmation(intl, isKnownContact = true, confirmMode = "NEVER"))
        }

        assertFalse(ContactMatcher.isInternationalOrPremium("+919876543210"))
        assertFalse(DirectPhoneController.needsCallConfirmation("+919876543210", isKnownContact = true, confirmMode = "UNKNOWN_ONLY"))
        assertTrue(DirectPhoneController.needsCallConfirmation("+919876543210", isKnownContact = false, confirmMode = "UNKNOWN_ONLY"))
    }
}
