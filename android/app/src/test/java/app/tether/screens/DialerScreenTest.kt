package app.tether.screens

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.widget.EditText
import app.tether.R
import app.tether.screens.PhoneFixture.ADA
import app.tether.screens.PhoneFixture.BOB
import app.tether.screens.PhoneFixture.LogRow
import app.tether.screens.PhoneFixture.app
import app.tether.screens.Screens.has
import app.tether.screens.Screens.tap
import app.tether.screens.Screens.texts
import app.tether.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** The phone's own dial pad and recent calls: typing, one Call button per SIM, carrier and secret codes, recents. */
@RunWith(ScreenRunner::class)
class DialerScreenTest {
    private fun s(id: Int, vararg args: Any) = app.getString(id, *args)
    private val telecom get() = shadowOf(app.getSystemService(TelecomManager::class.java))

    @Before fun setUp() {
        Screens.fresh()
        PhoneFixture.providers()
    }

    private fun open(intent: Intent.() -> Unit = { action = Intent.ACTION_DIAL }) =
        PhoneFixture.open(MainActivity::class.java, intent).get()

    private fun number(a: MainActivity) =
        Screens.all(Screens.root(a)).filterIsInstance<EditText>().single { it.isShown }.text.toString()

    /** Types [digits] on the keys ("+" is a long press on 0, as on the pad). */
    private fun type(a: MainActivity, digits: String) {
        for (d in digits) if (d == '+') Screens.longTap(Screens.require(a, "0")) else tap(a, d.toString())
    }

    @Test fun keysTypeDeleteAndClear() {
        val a = open()
        type(a, "123")
        assertEquals("123", number(a))
        tap(Screens.byDesc(a, s(R.string.dial_delete)))
        assertEquals("12", number(a))
        Screens.longTap(Screens.byDesc(a, s(R.string.dial_delete)))
        assertEquals("", number(a))
        Screens.longTap(Screens.require(a, "0"))
        assertEquals("a long press on 0 types +", "+", number(a))
    }

    @Test fun aTelLinkFillsTheNumber() {
        val a = open { data = Uri.parse("tel:$ADA") }
        assertEquals(ADA, number(a))
        assertTrue(telecom.allOutgoingCalls.isEmpty())
    }

    @Test fun newDialIntentsLeaveTheOtherTabAndOpenTheKeypad() {
        val c = PhoneFixture.open(MainActivity::class.java)
        val a = c.get()
        tap(Screens.byDesc(a, s(R.string.phone_contacts)))
        c.newIntent(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$BOB")))
        Screens.idle()
        assertEquals(BOB, number(a))
        assertTrue(Screens.byDesc(a, s(R.string.phone_tab)).isSelected)
        assertTrue(telecom.allOutgoingCalls.isEmpty())
    }

    @Test fun aDialIntentTakesPriorityOverTheRestoredTab() {
        val c = PhoneFixture.open(MainActivity::class.java)
        tap(Screens.byDesc(c.get(), s(R.string.phone_contacts)))
        val saved = Bundle()
        c.pause().saveInstanceState(saved).stop().destroy()

        val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$BOB"), app, MainActivity::class.java)
        val a = Robolectric.buildActivity(MainActivity::class.java, dial).create(saved).start().resume().visible().get()
        assertTrue(Screens.byDesc(a, s(R.string.phone_tab)).isSelected)
        assertEquals(BOB, number(a))
    }

    @Test fun oneSimHasOneCallButtonThatPlacesTheCall() {
        PhoneFixture.oneSim()
        val a = open()
        assertTrue(texts(a).toString(), has(a, s(R.string.dial)))
        type(a, "+10000000002")
        tap(a, s(R.string.dial))
        val out = telecom.lastOutgoingCall
        assertEquals(Uri.fromParts("tel", BOB, null), out.address)
        assertEquals("the field empties after dialing", "", number(a))
    }

    @Test fun twoSimsHaveACallButtonEachOnItsOwnSim() {
        PhoneFixture.twoSims()
        val a = open()
        val b = s(R.string.dial_on_sim, "Line B")
        assertTrue(texts(a).toString(), has(a, s(R.string.dial_on_sim, "Line A")) && has(a, b))
        type(a, "+10000000002")
        tap(a, b)
        @Suppress("DEPRECATION")
        assertEquals("placed on Line B's calling account", PhoneFixture.handle(3),
            telecom.lastOutgoingCall.extras.getParcelable<android.telecom.PhoneAccountHandle>(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE))
    }

    @Test fun aCarrierCodeGoesToUssdNotToACall() {
        PhoneFixture.oneSim()
        val a = open()
        type(a, "*100#")
        tap(a, s(R.string.dial))
        assertTrue("no call placed", telecom.allOutgoingCalls.isEmpty())
        val d = Screens.alert()!!
        assertTrue(Screens.dialogTexts(d).toString(), Screens.dialogTexts(d).contains("*100#"))
    }

    @Test fun aSecretCodeGoesToTheAppThatRegisteredIt() {
        PhoneFixture.oneSim()
        val a = open()
        type(a, "*#*#4636#*#*")
        tap(a, s(R.string.dial))
        assertTrue(telecom.allOutgoingCalls.isEmpty())
        assertEquals(listOf("4636"), shadowOf(app.getSystemService(TelephonyManager::class.java)).sentDialerSpecialCodes)
        assertEquals("", number(a))
    }

    @Test fun aLongPressOnOneCallsVoicemail() {
        PhoneFixture.oneSim()
        val a = open()
        Screens.longTap(Screens.require(a, "1"))
        assertEquals("voicemail", telecom.lastOutgoingCall.address.scheme)
    }

    @Test fun recentsListCallsWithNamesAndATapFillsTheNumber() {
        PhoneFixture.providers(listOf(LogRow(1, ADA, CallLog.Calls.MISSED_TYPE, 60_000), LogRow(2, BOB, CallLog.Calls.OUTGOING_TYPE, 120_000)),
            mapOf(ADA to "Ada Test"))
        val a = open { action = Intent.ACTION_MAIN }
        Screens.settle { has(a, "Ada Test") }
        assertTrue(texts(a).toString(), has(a, "Ada Test") && has(a, BOB))
        assertTrue(texts(a).toString(), texts(a).any { it.startsWith(s(R.string.call_type_missed)) })
        assertTrue(texts(a).toString(), texts(a).any { it.startsWith(s(R.string.call_type_out)) })
        tap(a, "Ada Test")
        assertEquals(ADA, number(a))
    }

    @Test fun noRecentCallsSaysSo() {
        val a = open { action = Intent.ACTION_MAIN }
        Screens.settle { has(a, s(R.string.dialer_recents_empty)) }
        assertTrue(texts(a).toString(), has(a, s(R.string.dialer_recents_empty)))
    }

    @Test fun missedFilterCanFindACallBeyondTheUnfilteredLimit() {
        val outgoing = (2L..152L).map { LogRow(it, BOB, CallLog.Calls.OUTGOING_TYPE, 100_000L - it * 100) }
        PhoneFixture.providers(outgoing + LogRow(1, ADA, CallLog.Calls.MISSED_TYPE, 180_000))
        val a = open { action = Intent.ACTION_MAIN }
        Screens.settle { Screens.list(a).adapter.count > 0 }
        assertFalse(Screens.rowTexts(Screens.list(a)).flatten().contains(ADA))
        tap(a, s(R.string.call_type_missed))
        Screens.settle { Screens.rowTexts(Screens.list(a)).flatten().contains(ADA) }
        assertEquals(1, Screens.list(a).adapter.count)
        tap(a, s(R.string.phone_all_calls))
        Screens.settle { Screens.list(a).adapter.count > 0 }
        assertFalse(Screens.rowTexts(Screens.list(a)).flatten().contains(ADA))
    }

    @Test fun theKeypadOpensAndHidesWithoutLosingTheDraft() {
        val a = open { action = Intent.ACTION_MAIN }
        tap(Screens.byDesc(a, s(R.string.phone_show_keypad)))
        type(a, "123")
        tap(Screens.byDesc(a, s(R.string.phone_hide_keypad)))
        assertFalse(Screens.all(Screens.root(a)).filterIsInstance<EditText>().any { it.isShown })
        tap(Screens.byDesc(a, s(R.string.phone_show_keypad)))
        assertEquals("123", number(a))
    }

    @Test fun aRestrictedCallerDoesNotExposeItsNumber() {
        PhoneFixture.providers(listOf(LogRow(1, ADA, CallLog.Calls.MISSED_TYPE, 60_000,
            presentation = CallLog.Calls.PRESENTATION_RESTRICTED)))
        val a = open { action = Intent.ACTION_MAIN }
        Screens.settle { has(a, s(R.string.unknown_caller)) }
        tap(Screens.byDesc(a, s(R.string.phone_call_details)))
        assertFalse(Screens.dialogTexts(Screens.alert()!!).any { it.contains(ADA) })
    }
}
