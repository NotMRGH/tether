package app.tether.screens

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.widget.EditText
import app.tether.R
import app.tether.data.ContactAccount
import app.tether.data.ContactSelection
import app.tether.hub.Phone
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
import org.robolectric.shadows.ShadowPopupMenu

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

    @Test fun displayPreferencesSelectTwoAccountsAndHideCachedNamesFromOtherAccounts() {
        Phone.reset()
        try {
            val personal = ContactAccount("Personal", "com.google", null)
            val work = ContactAccount("Work", "com.google", null)
            val workNumber = "+10000000003"
            val contact = Phone.contact("Hidden name", listOf(BOB to 2))
            Phone.rawContact(contact, "Personal account name", listOf(ADA to 2), account = personal)
            Phone.rawContact(Phone.contact("Local coworker"), "Work account name", listOf(workNumber to 2), account = work)
            Phone.call(BOB, CallLog.Calls.MISSED_TYPE, name = "Hidden name")
            Phone.call(ADA, CallLog.Calls.OUTGOING_TYPE, name = "Wrong cached name")
            Phone.call(workNumber, CallLog.Calls.INCOMING_TYPE)
            val a = open { action = Intent.ACTION_MAIN }
            tap(Screens.byDesc(a, s(R.string.phone_contacts)))
            selectOverflow(a, R.string.phone_display_preferences)
            Screens.settle { Screens.alert()?.listView?.adapter?.count == 4 }
            val picker = Screens.alert()!!
            val choices = picker.listView
            val apply = picker.getButton(AlertDialog.BUTTON_POSITIVE)
            assertTrue(choices.isItemChecked(0))
            val personalIndex = (0 until choices.adapter.count).single { choices.adapter.getItem(it).toString().contains("Personal") }
            val workIndex = (0 until choices.adapter.count).single { choices.adapter.getItem(it).toString().contains("Work") }
            Screens.tapRow(choices, 0)
            assertFalse(apply.isEnabled)
            Screens.tapRow(choices, personalIndex)
            Screens.tapRow(choices, workIndex)
            assertFalse(choices.isItemChecked(0))
            assertTrue(choices.isItemChecked(personalIndex) && choices.isItemChecked(workIndex))
            assertEquals(null, app.contactDisplaySelection)
            tap(apply)
            assertEquals(ContactSelection(setOf(personal, work)), app.contactDisplaySelection)
            val visible = listOf("Personal account name", "Work account name")
            Screens.settle { Screens.rowTexts(Screens.list(a)).flatten().containsAll(visible) }
            val contacts = Screens.rowTexts(Screens.list(a)).flatten()
            assertTrue(contacts.toString(), contacts.containsAll(visible))
            assertFalse(contacts.any { it.contains("Hidden name") || it.contains(BOB) })

            selectOverflow(a, R.string.phone_display_preferences)
            Screens.settle { Screens.alert()?.let { it !== picker && it.isShowing } == true }
            val reopened = Screens.alert()!!
            assertTrue(reopened.listView.isItemChecked(personalIndex) && reopened.listView.isItemChecked(workIndex))
            Screens.tapRow(reopened.listView, 0)
            assertFalse(reopened.listView.isItemChecked(personalIndex) || reopened.listView.isItemChecked(workIndex))
            tap(reopened.getButton(AlertDialog.BUTTON_NEGATIVE))

            tap(Screens.byDesc(a, s(R.string.phone_tab)))
            Screens.settle { Screens.rowTexts(Screens.list(a)).flatten().containsAll(visible) }
            val titles = Screens.rowTexts(Screens.list(a)).flatten()
            assertTrue(titles.toString(), titles.containsAll(visible + BOB))
            assertFalse(titles.toString(), titles.any { it == "Wrong cached name" || it == "Hidden name" })
        } finally {
            Phone.tearDown()
        }
    }

    @Test fun deleteEntryClearsAllCallsEvenFromTheMissedTabAfterConfirmation() {
        Phone.reset()
        try {
            Phone.call(ADA, CallLog.Calls.MISSED_TYPE)
            Phone.call(BOB, CallLog.Calls.OUTGOING_TYPE)
            val a = open { action = Intent.ACTION_MAIN }
            tap(a, s(R.string.call_type_missed))
            selectOverflow(a, R.string.phone_delete_entry)
            Screens.alert()!!.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            assertEquals(2, Phone.callIds().size)

            selectOverflow(a, R.string.phone_delete_entry)
            Screens.alert()!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            Screens.settle { has(a, s(R.string.phone_missed_empty)) }
            assertTrue(Phone.callIds().isEmpty())
            tap(a, s(R.string.phone_all_calls))
            Screens.settle { has(a, s(R.string.dialer_recents_empty)) }
            assertTrue(has(a, s(R.string.dialer_recents_empty)))
        } finally {
            Phone.tearDown()
        }
    }

    private fun selectOverflow(a: MainActivity, action: Int) {
        tap(Screens.byDesc(a, s(R.string.phone_more_options)))
        val popup = ShadowPopupMenu.getLatestPopupMenu()
        val item = popup.menu.getItem(0)
        assertEquals(s(action), item.title)
        shadowOf(popup).onMenuItemClickListener.onMenuItemClick(item)
        popup.dismiss()
        Screens.idle()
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
