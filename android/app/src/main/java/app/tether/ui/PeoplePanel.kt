package app.tether.ui

import android.Manifest
import android.accounts.AccountManager
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import app.tether.R
import app.tether.TetherApp
import app.tether.core.Contact
import app.tether.data.ContactAccount
import app.tether.data.ContactSelection
import java.text.Collator
import java.util.concurrent.Executor

/** A view of Android's address book and the same starred contacts used by linked devices. */
internal class PeoplePanel(
    private val activity: MainActivity,
    private val ui: PhoneUi,
    private val worker: Executor,
) {
    private val app = activity.application as TetherApp
    private val locale get() = activity.resources.configuration.locales[0]
    private val title = ui.heading(R.string.phone_contacts)
    private val menu = ui.overflow(R.string.phone_display_preferences, ::showDisplayPreferences)
    private val count = ui.label("", 14f, R.color.muted).apply {
        setPaddingRelative(ui.dp(20), 0, ui.dp(20), ui.dp(13))
    }
    private val search = EditText(activity).apply {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_FILTER
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        hint = activity.getString(R.string.phone_search)
        setTextColor(ui.color(R.color.text))
        setHintTextColor(ui.color(R.color.muted))
        textSize = 16f
        setPaddingRelative(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(10))
        minHeight = ui.dp(48)
        background = ui.shape(R.color.phone_panel, 15, R.color.phone_line)
        val icon = activity.getDrawable(R.drawable.ic_ui_search)?.mutate()?.apply {
            setTint(ui.color(R.color.muted))
            setBounds(0, 0, ui.dp(19), ui.dp(19))
        }
        setCompoundDrawablesRelative(icon, null, null, null)
        compoundDrawablePadding = ui.dp(9)
        setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                activity.dismissKeyboard()
                true
            }
        }
    }
    private val profile = FrameLayout(activity)
    private val state = FrameLayout(activity)
    private val rows = PhoneRows(::buildRow)
    private val list = ui.list().apply { adapter = rows }
    private val index = ui.column()
    private val add = ui.iconButton(R.drawable.ic_ui_add, R.string.phone_new_contact,
        R.color.background, R.color.accent, 18) { editContact() }

    private sealed interface Row {
        data class Heading(val label: String) : Row
        data class Person(val contact: Contact) : Row
    }

    private var contacts: List<Contact>? = null
    private var loadedSelection: ContactSelection? = null
    private var profileName: String? = null
    private var favorites = false
    private var request = 0

    val view = ui.column().apply {
        addView(ui.header(title, menu))
        addView(count)
        addView(search, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = ui.dp(20)
            marginEnd = ui.dp(20)
            bottomMargin = ui.dp(10)
        })
        addView(profile, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = ui.dp(20)
            marginEnd = ui.dp(20)
        })
        addView(FrameLayout(activity).apply {
            addView(ui.horizontal().apply {
                addView(list, LinearLayout.LayoutParams(0, -1, 1f))
                addView(index, LinearLayout.LayoutParams(ui.dp(26), -1).apply { topMargin = ui.dp(6); bottomMargin = ui.dp(78) })
            }, FrameLayout.LayoutParams(-1, -1))
            addView(state, FrameLayout.LayoutParams(-1, -1))
            addView(add, FrameLayout.LayoutParams(ui.dp(58), ui.dp(58), Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = ui.dp(20)
                bottomMargin = ui.dp(14)
            })
            add.elevation = ui.dp(4).toFloat()
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    init {
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render()
                list.setSelection(0)
            }
            override fun afterTextChanged(editable: android.text.Editable?) = Unit
        })
    }

    fun showFavorites(show: Boolean) {
        if (show == favorites) return
        favorites = show
        title.setText(if (show) R.string.phone_favorites else R.string.phone_contacts)
        menu.visibility = if (show) View.GONE else View.VISIBLE
        render()
        list.setSelection(0)
    }

    fun query() = search.text.toString()
    fun restoreQuery(value: String) { search.setText(value) }

    fun refresh() {
        val generation = ++request
        if (!activity.hasPermission(Manifest.permission.READ_CONTACTS)) {
            contacts = null
            profileName = null
            render()
            return
        }
        val selection = app.contactDisplaySelection
        if (loadedSelection != selection) contacts = null
        loadedSelection = selection
        if (contacts == null) render()
        val sortLocale = locale
        worker.execute {
            val collator = Collator.getInstance(sortLocale)
            val people = runCatching { app.contacts.addressBook(selection) }.getOrDefault(emptyList())
                .sortedWith(compareBy(collator, ::contactName))
            val ownName = runCatching { app.contacts.profileName() }.getOrNull()
            activity.runOnUiThread {
                if (activity.isDestroyed || generation != request) return@runOnUiThread
                contacts = people
                profileName = ownName
                render()
            }
        }
    }

    private fun showDisplayPreferences(): Unit = activity.withPermission(Manifest.permission.READ_CONTACTS) {
        activity.dismissKeyboard()
        menu.isEnabled = false
        worker.execute {
            val sources = runCatching { app.contacts.displaySources() }.getOrNull()
            val authenticators = runCatching { AccountManager.get(activity).authenticatorTypes.associateBy { it.type } }
                .getOrDefault(emptyMap())
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                menu.isEnabled = true
                if (!menu.isShown) return@runOnUiThread
                if (sources == null) {
                    Toast.makeText(activity, R.string.phone_contact_sources_failed, Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val selected = app.contactDisplaySelection
                val accounts = sources.accounts.toMutableMap()
                selected?.accounts?.forEach { accounts.putIfAbsent(it, 0) }
                val choices = listOf(null) + accounts.keys
                val checked = BooleanArray(choices.size) { index ->
                    val account = choices[index]
                    if (account == null) selected == null else selected?.accounts?.contains(account) == true
                }
                val labels = choices.map { account ->
                    val simSlot = sources.simSlots[account]
                    val label = when {
                        account == null -> activity.getString(R.string.phone_all_contacts)
                        account == ContactAccount.DEVICE -> activity.getString(R.string.phone_device_contacts)
                        simSlot != null -> activity.getString(R.string.phone_sim_contacts, simSlot + 1)
                        else -> {
                            val typeLabel = authenticators[account.type]?.let {
                                activity.packageManager.getText(it.packageName, it.labelId, null)?.toString()
                            } ?: if (account.type == "com.google") "Google" else account.type?.takeIf(String::isNotBlank)
                            listOfNotNull(typeLabel, account.name, account.dataSet).distinct().joinToString("\n")
                        }
                    }
                    val count = if (account == null) sources.total else accounts.getValue(account)
                    "$label\n${activity.getString(R.string.phone_contact_source_total, count)}"
                }.toTypedArray()
                AlertDialog.Builder(activity).setTitle(R.string.phone_display_preferences)
                    .setMultiChoiceItems(labels, checked) { dialog, index, isChecked ->
                        val picker = dialog as AlertDialog
                        checked[index] = isChecked
                        if (isChecked && index == 0) {
                            for (i in 1 until choices.size) {
                                checked[i] = false
                                picker.listView.setItemChecked(i, false)
                            }
                        } else if (isChecked) {
                            checked[0] = false
                            picker.listView.setItemChecked(0, false)
                        }
                        picker.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = checked.any { it }
                    }
                    .setPositiveButton(R.string.phone_apply_display) { _, _ ->
                        val selection = if (checked[0]) null else ContactSelection(choices.filterIndexed { i, _ -> checked[i] }.filterNotNull().toSet())
                        if (selection != selected) {
                            app.contactDisplaySelection = selection
                            refresh()
                            list.setSelection(0)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
        }
    }

    private fun render() {
        val allowed = activity.hasPermission(Manifest.permission.READ_CONTACTS)
        val people = contacts
        val query = query().trim()
        val showSearch = allowed && !favorites
        count.visibility = if (showSearch && people != null) View.VISIBLE else View.GONE
        if (people != null) count.text = activity.resources.getQuantityString(R.plurals.phone_contact_count, people.size, people.size)
        search.visibility = if (showSearch) View.VISIBLE else View.GONE
        add.visibility = if (!favorites) View.VISIBLE else View.GONE
        profile.visibility = if (showSearch && query.isEmpty()) View.VISIBLE else View.GONE
        if (profile.visibility == View.VISIBLE) renderProfile()
        list.setPaddingRelative(ui.dp(20), 0, ui.dp(14), ui.dp(if (favorites) 12 else 80))
        if (!allowed) {
            rows.items = emptyList()
            showIndex(emptyMap())
            showState(ui.emptyState(R.string.phone_contacts_access, R.drawable.ic_ui_contacts, R.string.phone_contacts_permission,
                R.string.ui_allow to { activity.withPermission(Manifest.permission.READ_CONTACTS) { refresh() } }))
            return
        }
        if (people == null) {
            showState(ProgressBar(activity).apply { contentDescription = activity.getString(R.string.phone_loading) }, ui.dp(32))
            return
        }
        val filtered = when {
            favorites -> people.filter { it.starred }
            query.isEmpty() -> people
            else -> search(people, query)
        }
        renderRows(filtered, withIndex = !favorites && query.isEmpty())
        val empty = when {
            filtered.isNotEmpty() -> null
            favorites -> ui.emptyState(R.string.phone_no_favorites, R.drawable.ic_ui_star,
                action = R.string.phone_browse_contacts to { activity.openContacts() })
            query.isNotEmpty() -> ui.emptyState(R.string.phone_no_matches, R.drawable.ic_ui_search)
            else -> ui.emptyState(R.string.phone_no_contacts, R.drawable.ic_ui_contacts)
        }
        showState(empty)
    }

    private fun renderRows(people: List<Contact>, withIndex: Boolean) {
        val sections = LinkedHashMap<String, Int>()
        rows.items = if (!withIndex) people.map { Row.Person(it) } else buildList {
            val groups = people.groupBy { section(contactName(it)) }
            val labels = groups.keys.sortedWith(Collator.getInstance(locale))
            for (label in labels) {
                sections[label] = size
                add(Row.Heading(label))
                for (person in groups.getValue(label)) add(Row.Person(person))
            }
        }
        showIndex(sections)
    }

    private fun section(name: String): String {
        val first = name.trim().firstOrNull()?.uppercase(locale) ?: return "#"
        return if (first.first().isLetter()) first else "#"
    }

    private fun showIndex(sections: Map<String, Int>) {
        index.removeAllViews()
        val height = activity.resources.configuration.screenHeightDp
        val showRail = sections.size in 2..28 && height - 320 >= sections.size * 15 &&
            activity.resources.configuration.fontScale <= 1.3f
        index.visibility = if (showRail) View.VISIBLE else View.GONE
        list.isFastScrollEnabled = !showRail && sections.size > 1
        if (!showRail) return
        for ((label, position) in sections) index.addView(ui.label(label, 11f, R.color.accent, medium = true).apply {
            gravity = Gravity.CENTER
            background = ui.press()
            ui.button(this) {
                activity.dismissKeyboard()
                list.setSelection(position)
            }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun showState(content: View?, size: Int = -1) {
        state.removeAllViews()
        state.visibility = if (content == null) View.GONE else View.VISIBLE
        if (content != null) state.addView(content, FrameLayout.LayoutParams(size, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = ui.dp(10)
        })
    }

    private fun search(people: List<Contact>, query: String): List<Contact> {
        val digits = asciiDigits(query).filter(Char::isDigit)
        val searchNumbers = digits.isNotEmpty() && query.none(Char::isLetter)
        return people.filter { person ->
            person.name.contains(query, ignoreCase = true) || person.emails.any { it.contains(query, ignoreCase = true) } ||
                searchNumbers && person.phones.any { asciiDigits(it.n).filter(Char::isDigit).contains(digits) }
        }
    }

    private fun contactName(contact: Contact) = contact.name.ifBlank {
        contact.phones.firstOrNull()?.n ?: contact.emails.firstOrNull() ?: activity.getString(R.string.phone_unknown_contact)
    }

    private fun buildRow(row: Row): View = when (row) {
        is Row.Heading -> ui.label(row.label, 13f, R.color.accent, medium = true).apply {
            setPaddingRelative(0, ui.dp(12), 0, ui.dp(4))
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        is Row.Person -> {
            val contact = row.contact
            val numbers = contact.phones.filter { it.n.isNotBlank() }
            val subtitle = numbers.firstOrNull()?.n?.let(::phoneNumberText) ?: contact.emails.firstOrNull()
            val call = if (numbers.isEmpty()) null else ui.iconButton(R.drawable.ic_ui_call, R.string.dial, R.color.accent) {
                if (numbers.size == 1) activity.openNumber(numbers.single().n) else details(contact)
            }
            ui.row(contactName(contact), subtitle, end = call) { details(contact) }
        }
    }

    private fun details(contact: Contact) {
        activity.dismissKeyboard()
        val phones = contact.phones.filter { it.n.isNotBlank() }
        val favorite = if (contact.starred) R.string.phone_remove_favorite else R.string.phone_add_favorite
        AlertDialog.Builder(activity).setTitle(contactName(contact))
            .apply {
                if (phones.isEmpty()) setMessage(contact.emails.takeIf { it.isNotEmpty() }?.joinToString("\n")
                    ?: activity.getString(R.string.phone_no_number))
                else setItems(phones.map { item ->
                    listOfNotNull(phoneNumberText(item.n), item.label?.takeIf(String::isNotBlank)).joinToString(" · ")
                }.toTypedArray()) { _, index -> activity.openNumber(phones[index].n) }
            }
            .setPositiveButton(favorite) { _, _ -> star(contact) }
            .setNeutralButton(R.string.phone_edit_contact) { _, _ -> editContact(contact) }
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    private fun star(contact: Contact) = activity.withPermission(Manifest.permission.WRITE_CONTACTS) {
        worker.execute {
            val ok = app.contacts.setStarred(contact.id, !contact.starred) > 0
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                if (ok) refresh()
                else Toast.makeText(activity, R.string.phone_favorite_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun editContact(contact: Contact? = null) {
        activity.dismissKeyboard()
        val intent = if (contact == null) Intent(Intent.ACTION_INSERT).setType(ContactsContract.Contacts.CONTENT_TYPE)
            else Intent(Intent.ACTION_EDIT, Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, contact.id.toString()))
        runCatching { activity.startActivity(intent) }.onFailure {
            Toast.makeText(activity, R.string.phone_contact_app_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderProfile() {
        profile.removeAllViews()
        profile.background = ui.shape(R.color.surface, 16, R.color.phone_line)
        profile.setPaddingRelative(ui.dp(12), 0, ui.dp(6), 0)
        val chevron = ui.iconButton(R.drawable.ic_ui_chevron_right, R.string.phone_my_card, action = ::showProfile)
        profile.addView(ui.row(activity.getString(R.string.phone_my_card), profileName, leadingIcon = R.drawable.ic_ui_person,
            end = chevron, action = ::showProfile), FrameLayout.LayoutParams(-1, -2))
    }

    private fun showProfile() {
        val numbers = runCatching { app.sims.sims() }.getOrDefault(emptyList()).mapNotNull { sim ->
            val number = sim.optString("number")
            if (number.isBlank()) null else listOf(sim.optString("name"), phoneNumberText(number)).joinToString(" · ")
        }
        val message = numbers.joinToString("\n").ifEmpty { activity.getString(R.string.phone_no_profile) }
        AlertDialog.Builder(activity).setTitle(profileName ?: activity.getString(R.string.phone_my_card))
            .setMessage(message).setPositiveButton(R.string.action_close, null).show()
    }
}
