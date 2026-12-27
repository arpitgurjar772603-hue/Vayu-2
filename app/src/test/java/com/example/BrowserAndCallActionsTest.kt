package com.example

import com.example.ai.ActionParseResult
import com.example.ai.ActionParser
import com.example.browser.BrowserUrlValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BrowserAndCallActionsTest {

    @Test
    fun browserUrlValidatorBlocksDangerousSchemes() {
        val blocked = listOf(
            "file:///etc/passwd",
            "content://com.android.contacts/contacts",
            "intent://scan/#Intent;scheme=zxing;end",
            "javascript:alert(1)",
            "data:text/html,<h1>hi</h1>",
            "blob:https://example.com/123",
            "tel:1234567890",
            "sms:1234567890",
            "mailto:test@example.com",
            "about:blank",
            ""
        )
        blocked.forEach { url ->
            assertFalse("Expected URL to be blocked: $url", BrowserUrlValidator.isAllowedHttpUrl(url))
        }
        assertTrue(BrowserUrlValidator.isAllowedHttpUrl("https://example.com/path?a=1"))
        assertTrue(BrowserUrlValidator.isAllowedHttpUrl("http://example.org"))
    }

    @Test
    fun actionParserAcceptsValidBrowserActionsAndRejectsBlockedUrls() {
        val okBrowse = ActionParser.parse("""{"action":"browse","args":{"url":"https://en.wikipedia.org/wiki/Moon"}}""")
        assertTrue(okBrowse is ActionParseResult.Valid)
        assertEquals("browse", (okBrowse as ActionParseResult.Valid).action.action)

        val blockedSchemes = listOf(
            "file:///sdcard/secret.txt",
            "content://sms/inbox",
            "intent://example#Intent;end",
            "javascript:void(0)",
            "data:text/plain,abc"
        )
        blockedSchemes.forEach { bad ->
            val res = ActionParser.parse("""{"action":"browse","args":{"url":"$bad"}}""")
            assertTrue("Expected browse to reject $bad", res is ActionParseResult.Invalid)

            val openRes = ActionParser.parse("""{"action":"open_url","args":{"url":"$bad"}}""")
            assertTrue("Expected open_url to reject $bad", openRes is ActionParseResult.Invalid)
        }

        val okSearch = ActionParser.parse("""{"action":"browser_search","args":{"query":"Jaipur moonrise today"}}""")
        assertTrue(okSearch is ActionParseResult.Valid)
        assertEquals("Jaipur moonrise today", (okSearch as ActionParseResult.Valid).action.query)

        assertTrue(ActionParser.parse("""{"action":"browser_search","args":{}}""") is ActionParseResult.Invalid)
        assertTrue(ActionParser.parse("""{"action":"browser_read"}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"browser_click","args":{"selector":"button.submit"}}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"browser_click","args":{}}""") is ActionParseResult.Invalid)
        assertTrue(ActionParser.parse("""{"action":"browser_type","args":{"selector":"#q","text":"Jaipur"}}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"browser_type","args":{"selector":"#q"}}""") is ActionParseResult.Invalid)
        assertTrue(ActionParser.parse("""{"action":"browser_scroll","args":{"direction":"down"}}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"browser_screenshot"}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"browser_show","args":{"window":"floating"}}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"browser_hide"}""") is ActionParseResult.Valid)
    }

    @Test
    fun actionParserValidatesCallAndContactActions() {
        val callOk = ActionParser.parse("""{"action":"call_contact","args":{"label":"Mummy","sim":"SIM1","contact_type":"mobile"}}""")
        assertTrue(callOk is ActionParseResult.Valid)
        val a = (callOk as ActionParseResult.Valid).action
        assertEquals("Mummy", a.label)
        assertEquals("SIM1", a.sim)
        assertEquals("mobile", a.contactType)

        assertTrue(ActionParser.parse("""{"action":"call_contact","args":{}}""") is ActionParseResult.Invalid)
        assertTrue(ActionParser.parse("""{"action":"redial"}""") is ActionParseResult.Valid)
        val logRes = ActionParser.parse("""{"action":"call_log_read","args":{"filter":"missed","count":5}}""")
        assertTrue(logRes is ActionParseResult.Valid)
        assertEquals("missed", (logRes as ActionParseResult.Valid).action.filter)
        assertEquals(5, logRes.action.count)

        assertTrue(ActionParser.parse("""{"action":"call_back_missed"}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"answer_call"}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"reject_call"}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"end_call"}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"speaker_toggle","args":{"enabled":true}}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"mute_toggle","args":{"enabled":false}}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"contacts_list_favorites","args":{"count":10}}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"contact_add","args":{"label":"Ravi","number":"9876543210"}}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"contact_add","args":{"label":"Ravi"}}""") is ActionParseResult.Invalid)
        assertTrue(ActionParser.parse("""{"action":"contact_edit","args":{"label":"Ravi","number":"9876500000"}}""") is ActionParseResult.Valid)
        assertTrue(ActionParser.parse("""{"action":"open_dialer"}""") is ActionParseResult.Valid)
    }
}
