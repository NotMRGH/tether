package app.tether.audio

import android.content.SharedPreferences

/** The preferred method for opening the call's uplink. The helper can still try other routes. */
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

    fun select(method: Method) {
        prefs.edit().apply {
            if (method == Method.AUTO) remove(OVERRIDE).remove(RECOMMENDED)
            else putString(OVERRIDE, method.wire)
        }.apply()
    }

    fun rememberSelfTest(value: String?) {
        val method = Method.fromWire(value)?.takeUnless { it == Method.AUTO } ?: return
        prefs.edit().putString(RECOMMENDED, method.wire).apply()
    }

    private companion object {
        const val OVERRIDE = "inject_override"
        // Earlier versions used this key for both self-tests and ADB preferences.
        const val RECOMMENDED = "inject"
    }
}
