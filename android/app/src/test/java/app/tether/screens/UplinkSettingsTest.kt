package app.tether.screens

import android.view.View
import app.tether.R
import app.tether.audio.UplinkPreference
import app.tether.audio.UplinkPreference.Method
import app.tether.ui.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(ScreenRunner::class)
class UplinkSettingsTest {
    private val app get() = PhoneFixture.app
    private val preference get() = app.hub.uplinkPreference

    @Before fun setUp() = Screens.fresh()

    @Test fun manualChoiceSurvivesASelfTest() {
        app.prefs.edit().putString("inject", "intercept").apply()
        val settings = PhoneFixture.open(SettingsActivity::class.java).get()

        assertEquals(Method.INTERCEPT, preference.preferred)
        assertTrue(Screens.has(settings, settings.getString(R.string.ui_uplink_auto_preferred, "intercept")))
        choose(settings, "telephony_tx")
        assertTrue(Screens.has(settings, "telephony_tx"))

        preference.rememberSelfTest("policy_mix")
        val saved = UplinkPreference(app.prefs)
        assertEquals(Method.TELEPHONY_TX, saved.selection)
        assertEquals(Method.TELEPHONY_TX, saved.preferred)
    }

    @Test fun automaticRestoresTheDefaultOrderAndCanLearnAgain() {
        preference.select(Method.TELEPHONY_TX)
        preference.rememberSelfTest("policy_mix")
        val settings = PhoneFixture.open(SettingsActivity::class.java).get()
        choose(settings, settings.getString(R.string.ui_uplink_auto))

        assertEquals(Method.AUTO, preference.selection)
        assertEquals(Method.AUTO, preference.preferred)
        preference.rememberSelfTest("intercept")
        assertEquals(Method.INTERCEPT, preference.preferred)
    }

    @Test @Config(qualifiers = "fa") fun persianPickerIsLocalizedAndRightToLeft() {
        val settings = PhoneFixture.open(SettingsActivity::class.java).get()
        val title = Screens.require(settings, "روش ارسال صدا")

        assertEquals(View.LAYOUT_DIRECTION_RTL, title.layoutDirection)
        choose(settings, "policy_mix")
        assertEquals(Method.POLICY_MIX, preference.preferred)
        choose(settings, "خودکار")
        assertEquals(Method.AUTO, preference.preferred)
    }

    private fun choose(settings: SettingsActivity, label: String) {
        Screens.tap(settings, settings.getString(R.string.ui_uplink_method))
        val choices = checkNotNull(Screens.alert()).listView
        Screens.tapRow(choices, Screens.rowWith(choices, label))
    }
}
