package app.tether.audio

import android.content.SharedPreferences

/**
 * The first route to try when opening a call's uplink (Settings › Uplink method). The helper still tries the others
 * after it (`UplinkRoutes.fixedOrAuto`), so a manual choice that does not open never leaves a call without uplink.
 * [Method.AUTO] is what every version before this setting did: the last self-test's choice first, else the helper's
 * own order.
 */
internal class UplinkPreference(private val prefs: SharedPreferences) {
    enum class Method(val wire: String) {
        AUTO("auto"), INTERCEPT("intercept"), TELEPHONY_TX("telephony_tx"), POLICY_MIX("policy_mix");

        companion object {
            fun fromWire(value: String?): Method? = entries.firstOrNull { it.wire == value }
        }
    }

    val selection: Method
        get() = Method.fromWire(prefs.getString(OVERRIDE, null)) ?: Method.AUTO

    val preferred: Method
        get() = selection.takeUnless { it == Method.AUTO }
            ?: Method.fromWire(prefs.getString(RECOMMENDED, null)) ?: Method.AUTO

    /** A manual choice, or back to Automatic (the self-test's remembered choice is kept: Automatic works as before). */
    fun select(method: Method) {
        prefs.edit().apply {
            if (method == Method.AUTO) remove(OVERRIDE)
            else putString(OVERRIDE, method.wire)
        }.apply()
    }

    /** Forgets the manual choice and the self-test's choice: the helper's own order (`dbg.sh inject auto`). */
    fun reset() {
        prefs.edit().remove(OVERRIDE).remove(RECOMMENDED).apply()
    }

    fun rememberSelfTest(value: String?) {
        val method = Method.fromWire(value)?.takeUnless { it == Method.AUTO } ?: return
        prefs.edit().putString(RECOMMENDED, method.wire).apply()
    }

    private companion object {
        const val OVERRIDE = "inject_override"
        // Older versions stored both their self-test and ADB preference here.
        const val RECOMMENDED = "inject"
    }
}
