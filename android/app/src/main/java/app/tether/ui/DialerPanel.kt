package app.tether.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.text.InputType
import android.text.TextUtils
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import app.tether.R
import app.tether.TetherApp
import app.tether.core.CallEntry
import app.tether.data.ContactSelection
import app.tether.data.Ussd
import app.tether.data.UssdCode
import app.tether.telecom.CallRegistry
import app.tether.telecom.CallScreen
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executor

/** Call history and the local dial pad, used by the launcher and Android's dial intents. */
internal class DialerPanel(
    private val activity: MainActivity,
    private val ui: PhoneUi,
    private val worker: Executor,
) {
    private val app = activity.application as TetherApp
    private val number = EditText(activity).apply {
        hint = activity.getString(R.string.dialer_hint)
        contentDescription = hint
        textSize = 30f
        setTextColor(ui.color(R.color.text))
        setHintTextColor(ui.color(R.color.muted))
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        inputType = InputType.TYPE_CLASS_PHONE
        setSingleLine(true)
        gravity = Gravity.CENTER
        textDirection = View.TEXT_DIRECTION_LTR
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        showSoftInputOnFocus = false
        background = ui.shape(R.color.background, 14)
        setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
    }

    private val history = ui.column()
    private val historyMenu = ui.overflow(R.string.phone_delete_entry, ::confirmClearHistory)
    private val historyState = FrameLayout(activity)
    private val recentRows = PhoneRows(::recentRow)
    private val list = ui.list().apply {
        adapter = recentRows
        setPaddingRelative(ui.dp(20), 0, ui.dp(14), ui.dp(78))
    }
    private val calls = ui.horizontal()
    private val keypad = ScrollView(activity)
    private val keypadButton = ui.iconButton(R.drawable.ic_ui_dialpad, R.string.phone_show_keypad,
        R.color.background, R.color.accent, 18) { expand(true) }
    private val filters = listOf(R.string.phone_all_calls, R.string.call_type_missed).mapIndexed { i, label ->
        ui.label(activity.getString(label), 15f, medium = true).apply {
            gravity = Gravity.CENTER
            minHeight = ui.dp(44)
            ui.button(this) { filter(i == 1) }
        }
    }
    private val compact get() = activity.resources.configuration.screenHeightDp in 1..560
    private var showMissed = false
    private var readRequest = 0
    private var loaded = false
    private var loadedSelection: ContactSelection? = null
    private var loadedWithContacts = false
    private var lines: List<Line>? = null
    private var dialerMessage: Int? = null

    private data class Line(val sub: Int, val name: String)
    private class Recent(val call: CallEntry, val name: String?) {
        val earlier = ArrayList<CallEntry>()
    }

    var expanded = false
        private set

    val view = ui.column().apply {
        addView(history, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(keypad, LinearLayout.LayoutParams(-1, -2))
    }

    init {
        history.addView(ui.header(ui.heading(R.string.phone_tab), historyMenu))
        history.addView(ui.horizontal().apply {
            setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4))
            background = ui.shape(R.color.phone_panel, 16)
            for (filter in filters) addView(filter, LinearLayout.LayoutParams(0, -2, 1f))
        }, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = ui.dp(20)
            marginEnd = ui.dp(20)
            bottomMargin = ui.dp(8)
        })
        history.addView(FrameLayout(activity).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(historyState, FrameLayout.LayoutParams(-1, -1))
            addView(keypadButton, FrameLayout.LayoutParams(ui.dp(58), ui.dp(58), Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = ui.dp(20)
                bottomMargin = ui.dp(14)
            })
            keypadButton.elevation = ui.dp(4).toFloat()
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        buildKeypad()
        applyExpanded()
        styleFilters()
    }

    fun refresh(roleMessage: Int?) {
        dialerMessage = roleMessage
        refreshLines()
        loadHistory()
    }

    private fun refreshLines() {
        val available = runCatching { app.sims.sims().map { Line(it.getInt("sub"), it.getString("name")) } }.getOrDefault(emptyList())
        if (lines == available) return
        lines = available
        calls.removeAllViews()
        if (available.size > 1) for (line in available) callButton(activity.getString(R.string.dial_on_sim, line.name), line.sub)
        else callButton(activity.getString(R.string.dial), available.firstOrNull()?.sub)
    }

    fun open(draft: String) {
        number.setText(draft)
        number.setSelection(number.length())
        expand(true)
    }

    fun showHistory(missedOnly: Boolean) {
        expand(false)
        filter(missedOnly)
    }

    fun expand(show: Boolean) {
        if (expanded == show) return
        expanded = show
        applyExpanded()
        activity.updateBackHandler()
    }

    private fun applyExpanded() {
        keypad.visibility = if (expanded) View.VISIBLE else View.GONE
        keypadButton.visibility = if (expanded) View.GONE else View.VISIBLE
        history.visibility = if (expanded && compact) View.GONE else View.VISIBLE
        list.setPaddingRelative(ui.dp(20), 0, ui.dp(14), ui.dp(if (expanded) 0 else 78))
        if (!expanded && number.hasFocus()) activity.dismissKeyboard()
    }

    fun save(out: Bundle) {
        out.putString("dialer.number", number.text.toString())
        out.putInt("dialer.caret", number.selectionStart)
        out.putBoolean("dialer.keypad", expanded)
        out.putBoolean("dialer.missed", showMissed)
    }

    fun restore(saved: Bundle) {
        number.setText(saved.getString("dialer.number").orEmpty())
        number.setSelection(saved.getInt("dialer.caret").coerceIn(0, number.length()))
        expanded = saved.getBoolean("dialer.keypad")
        showMissed = saved.getBoolean("dialer.missed")
        applyExpanded()
        styleFilters()
    }

    private fun filter(missedOnly: Boolean) {
        if (showMissed == missedOnly) return
        showMissed = missedOnly
        loaded = false
        recentRows.items = emptyList()
        list.setSelection(0)
        styleFilters()
        loadHistory()
    }

    private fun styleFilters() {
        filters.forEachIndexed { i, view ->
            view.isSelected = (i == 1) == showMissed
            view.setTextColor(ui.color(if (view.isSelected) R.color.accent else R.color.muted))
            view.background = ui.press(if (view.isSelected) ui.shape(R.color.phone_selected, 12) else null)
        }
    }

    private fun loadHistory() {
        val request = ++readRequest
        if (!activity.hasPermission(Manifest.permission.READ_CALL_LOG)) {
            loaded = false
            recentRows.items = emptyList()
            showHistoryAccess()
            return
        }
        val selection = app.contactDisplaySelection
        val canReadContacts = activity.hasPermission(Manifest.permission.READ_CONTACTS)
        if (loadedSelection != selection || loadedWithContacts != canReadContacts) {
            loaded = false
            recentRows.items = emptyList()
        }
        loadedSelection = selection
        loadedWithContacts = canReadContacts
        if (!loaded) showHistoryState(ProgressBar(activity).apply {
            contentDescription = activity.getString(R.string.phone_loading)
        }, size = ui.dp(32))
        val missedOnly = showMissed
        worker.execute {
            val calls = runCatching { app.callLog.recent(missedOnly) }.getOrDefault(emptyList())
            val zone = ZoneId.systemDefault()
            fun day(call: CallEntry) = Instant.ofEpochMilli(call.date).atZone(zone).toLocalDate()
            val findName = if (canReadContacts && calls.isNotEmpty()) historyNameLookup(selection) else { _: String -> null }
            val rows = ArrayList<Recent>()
            for (call in calls) {
                val num = callable(call.num)
                val previous = rows.lastOrNull()
                if (num.isNotEmpty() && previous?.call?.num == num && previous.call.type == call.type &&
                    previous.call.sub == call.sub && day(previous.call) == day(call)) {
                    previous.earlier.add(call)
                } else {
                    rows.add(Recent(call, num.takeIf(String::isNotEmpty)?.let(findName)))
                }
            }
            activity.runOnUiThread {
                if (activity.isDestroyed || request != readRequest) return@runOnUiThread
                loaded = true
                recentRows.items = rows
                if (rows.isEmpty()) showHistoryState(ui.emptyState(
                    if (showMissed) R.string.phone_missed_empty else R.string.dialer_recents_empty, R.drawable.ic_ui_call))
                else showHistoryState(null)
            }
        }
    }

    private fun historyNameLookup(selection: ContactSelection?): (String) -> String? {
        // Call-log cached names can refer to contacts outside the selected accounts or to deleted contacts.
        if (selection == null) {
            val resolved = HashMap<String, String?>()
            return { number ->
                if (number !in resolved) resolved[number] = app.contacts.nameFor(number)?.takeIf(String::isNotBlank)
                resolved[number]
            }
        }
        return app.contacts.scopedNames(app.contacts.readScoped(selection).orEmpty())
    }

    private fun confirmClearHistory() {
        val permission = Manifest.permission.WRITE_CALL_LOG
        if (!activity.hasPermission(permission) && !app.sims.isDialer()) {
            AlertDialog.Builder(activity).setMessage(R.string.phone_delete_history_role)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ui_set_default) { _, _ -> activity.requestDialerRole() }.show()
            return
        }
        AlertDialog.Builder(activity).setTitle(R.string.phone_delete_entry)
            .setMessage(R.string.phone_delete_history_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.dial_delete) { _, _ -> activity.withPermission(permission, ::clearHistory) }
            .show()
    }

    private fun clearHistory() {
        historyMenu.isEnabled = false
        app.hub.clearCallHistory { deleted ->
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                historyMenu.isEnabled = true
                if (deleted) {
                    recentRows.items = emptyList()
                    loaded = false
                    loadHistory()
                }
                val message = if (deleted) R.string.phone_history_deleted else R.string.phone_delete_history_failed
                Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showHistoryAccess() {
        val defaultDialer = app.sims.isDialer()
        val body = if (defaultDialer) R.string.phone_history_permission else R.string.phone_history_role
        val button = if (defaultDialer) R.string.ui_allow else R.string.ui_set_default
        showHistoryState(ui.emptyState(R.string.phone_history_access, R.drawable.ic_ui_call, dialerMessage ?: body, button to {
            if (defaultDialer) activity.withPermission(Manifest.permission.READ_CALL_LOG) { loadHistory() }
            else activity.requestDialerRole()
        }))
    }

    private fun showHistoryState(state: View?, size: Int = -1) {
        historyState.removeAllViews()
        historyState.visibility = if (state == null) View.GONE else View.VISIBLE
        if (state != null) historyState.addView(state, FrameLayout.LayoutParams(size, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = ui.dp(12)
        })
    }

    private fun recentRow(recent: Recent): View {
        val call = recent.call
        val num = callable(call.num)
        val title = recent.name ?: num.ifEmpty { activity.getString(R.string.unknown_caller) }
        val kind = callKind(call.type)
        val line = lines?.takeIf { it.size > 1 }?.find { it.sub == call.sub }?.name
        val subtitle = listOfNotNull(kind, line).joinToString(" · ")
        val time = if (DateUtils.isToday(call.date)) DateUtils.formatDateTime(activity, call.date, DateUtils.FORMAT_SHOW_TIME)
            else DateUtils.getRelativeTimeSpanString(call.date, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS,
                DateUtils.FORMAT_ABBREV_RELATIVE)
        val details = { callDetails(title, recent, num, subtitle) }
        val info = ui.iconButton(R.drawable.ic_ui_info, R.string.phone_call_details, action = details)
        val count = recent.earlier.size + 1
        return ui.row(if (count > 1) "$title ($count)" else title, subtitle, time,
            highlighted = call.type == CallLog.Calls.MISSED_TYPE, end = info,
            action = if (num.isEmpty()) details else { { open(num) } })
    }

    private fun callDetails(title: String, recent: Recent, num: String, subtitle: String) {
        val times = (listOf(recent.call) + recent.earlier).joinToString("\n") { call ->
            val date = DateUtils.formatDateTime(activity, call.date, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)
            val duration = call.dur.takeIf { it > 0 }?.let { DateUtils.formatElapsedTime(it.toLong()) }
            listOfNotNull(date, duration).joinToString(" · ")
        }
        AlertDialog.Builder(activity).setTitle(title)
            .setMessage(listOfNotNull(num.takeIf(String::isNotEmpty)?.let(::phoneNumberText), subtitle, times).joinToString("\n"))
            .setNegativeButton(R.string.action_close, null)
            .apply { if (num.isNotEmpty()) setPositiveButton(R.string.phone_show_keypad) { _, _ -> open(num) } }
            .show()
    }

    private fun callable(value: String) = value.trim().takeUnless { it.startsWith("-") }.orEmpty()

    private fun callKind(type: Int) = activity.getString(when (type) {
        CallLog.Calls.MISSED_TYPE -> R.string.call_type_missed
        CallLog.Calls.OUTGOING_TYPE -> R.string.call_type_out
        CallLog.Calls.REJECTED_TYPE -> R.string.call_type_rejected
        CallLog.Calls.BLOCKED_TYPE -> R.string.call_type_blocked
        else -> R.string.call_type_in
    })

    private fun buildKeypad() {
        keypad.background = ui.shape(R.color.phone_panel, 22, R.color.phone_line)
        keypad.isVerticalScrollBarEnabled = false
        val pad = ui.column().apply {
            setPaddingRelative(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        }
        pad.addView(ui.horizontal().apply {
            addView(ui.iconButton(R.drawable.ic_ui_collapse, R.string.phone_hide_keypad) { expand(false) },
                LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
            addView(number, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ui.iconButton(R.drawable.ic_ui_backspace, R.string.dial_delete) { erase() }.apply {
                setOnLongClickListener { number.setText(""); true }
            }, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
        })
        val keys = listOf("1" to activity.getString(R.string.phone_voicemail), "2" to "ABC", "3" to "DEF",
            "4" to "GHI", "5" to "JKL", "6" to "MNO",
            "7" to "PQRS", "8" to "TUV", "9" to "WXYZ",
            "*" to activity.getString(R.string.phone_pause), "0" to "+", "#" to activity.getString(R.string.phone_wait))
        for (row in keys.chunked(3)) pad.addView(ui.horizontal().apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            for ((digit, sub) in row) addView(key(digit, sub), LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3))
            })
        })
        pad.addView(calls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(5) })
        keypad.addView(pad, FrameLayout.LayoutParams(minOf(activity.resources.displayMetrics.widthPixels, ui.dp(520)), -2, Gravity.CENTER_HORIZONTAL))
    }

    private fun key(digit: String, letters: String) = ui.column().apply {
        gravity = Gravity.CENTER
        minimumHeight = ui.dp(if (compact) 46 else 52)
        setPadding(0, ui.dp(3), 0, ui.dp(3))
        background = ui.press(ui.shape(R.color.surface, 13), 13)
        addView(ui.label(digit, 25f, medium = true).apply { gravity = Gravity.CENTER })
        addView(ui.label(letters, 10f, R.color.muted).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.1f
        })
        contentDescription = digit
        ui.button(this) { insert(digit) }
        val hold: (() -> Unit)? = when (digit) {
            "0" -> { { insert("+") } }
            "1" -> ::voicemail
            "*" -> { { insert(",") } }
            "#" -> { { insert(";") } }
            else -> null
        }
        if (hold != null) setOnLongClickListener { hold(); true }
    }

    private fun callButton(label: String, sub: Int?) {
        calls.addView(ui.horizontal().apply {
            gravity = Gravity.CENTER
            setPaddingRelative(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
            minimumHeight = ui.dp(48)
            background = ui.press(ui.shape(R.color.ok, 16), 16)
            addView(ui.icon(R.drawable.ic_ui_call, R.color.background),
                LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)).apply { marginEnd = ui.dp(8) })
            addView(ui.label(label, 15f, R.color.background, medium = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1, TypedValue.COMPLEX_UNIT_SP)
            }, LinearLayout.LayoutParams(-2, -2))
            ui.button(this) { place(sub) }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(4); marginEnd = ui.dp(4) })
    }

    private fun editDigits(value: String, backspace: Boolean = false) {
        val start = number.selectionStart.takeIf { it >= 0 } ?: number.length()
        val end = number.selectionEnd.takeIf { it >= 0 } ?: start
        val left = if (backspace && start == end) (start - 1).coerceAtLeast(0) else minOf(start, end)
        number.text.replace(left, maxOf(start, end), value)
        number.setSelection(left + value.length)
    }

    private fun insert(value: String) = editDigits(value)
    private fun erase() = editDigits("", backspace = true)

    private fun place(sub: Int?) {
        val dial = asciiDigits(number.text.toString().trim())
        if (dial.isEmpty()) return
        CallScreen.secretCode(dial)?.let { code ->
            runCatching { activity.getSystemService(TelephonyManager::class.java).sendDialerSpecialCode(code) }
                .onFailure { dialError(it.javaClass.simpleName) }
            number.setText("")
            return
        }
        activity.withPermission(Manifest.permission.CALL_PHONE) {
            if (UssdCode.valid(dial)) ussd(dial, sub)
            else {
                val error = CallRegistry.dial(activity, dial, sub)
                if (error != null) dialError(error) else number.setText("")
            }
        }
    }

    private fun ussd(code: String, sub: Int?) {
        val dialog = AlertDialog.Builder(activity).setTitle(code).setMessage(R.string.ussd_waiting)
            .setPositiveButton(android.R.string.ok, null).show()
        Thread {
            val result = Ussd(activity).send(code, sub)
            activity.runOnUiThread {
                if (dialog.isShowing && !activity.isDestroyed) dialog.setMessage(
                    if (result.optBoolean("ok")) result.optString("text")
                    else activity.getString(R.string.ussd_failed) + "\n" + result.optString("err"))
            }
        }.start()
        number.setText("")
    }

    @SuppressLint("MissingPermission")
    private fun voicemail() = activity.withPermission(Manifest.permission.CALL_PHONE) {
        val extras = Bundle()
        app.sims.accountFor(null)?.let { extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) }
        runCatching {
            activity.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("voicemail", "", null), extras)
        }.onFailure { dialError(it.message ?: it.javaClass.simpleName) }
    }

    private fun dialError(error: String) =
        Toast.makeText(activity, activity.getString(R.string.dial_failed, error), Toast.LENGTH_LONG).show()
}

internal fun asciiDigits(value: String): String = buildString(value.length) {
    for (ch in value) append(ch.digitToIntOrNull()?.digitToChar() ?: ch)
}

/** Isolate left-to-right numbers in a dialog containing right-to-left text. */
internal fun phoneNumberText(value: String) = "\u2066$value\u2069"
