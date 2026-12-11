package app.tether.data

import app.tether.core.numberKey

import android.content.ContentProviderOperation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.util.Base64
import app.tether.core.Contact
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import app.tether.core.Phone as PhoneEntry

/** A source in Android's contacts provider. The empty account identifies device-only contacts. */
internal data class ContactAccount(val name: String?, val type: String?, val dataSet: String?) {
    fun fields() = JSONArray(listOf(name, type, dataSet))

    companion object {
        val DEVICE = ContactAccount(null, null, null)

        fun decode(fields: JSONArray): ContactAccount {
            fun part(index: Int) = if (fields.isNull(index)) null else fields.getString(index)
            return ContactAccount(part(0), part(1), part(2))
        }
    }
}

/** A nonempty account filter. A null selection represents all contacts. */
internal data class ContactSelection(val accounts: Set<ContactAccount>) {
    init { require(accounts.isNotEmpty()) }

    fun encode() = JSONArray(accounts.map(ContactAccount::fields).sortedBy { it.toString() }).toString()

    fun version(provider: String?): String {
        // Keep the existing sync version for a saved single-account selection.
        val identity = accounts.singleOrNull()?.fields()?.toString() ?: encode()
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        return hash.take(12).joinToString("") { "%02x".format(it) } + ":${provider ?: "unavailable"}"
    }

    companion object {
        fun decode(value: String?) = value?.let {
            val stored = JSONArray(it)
            val accounts = if (stored.optJSONArray(0) == null) setOf(ContactAccount.decode(stored))
                else (0 until stored.length()).mapTo(linkedSetOf()) { index -> ContactAccount.decode(stored.getJSONArray(index)) }
            ContactSelection(accounts)
        }
    }
}

internal data class ContactSources(val total: Int, val accounts: Map<ContactAccount, Int>, val simSlots: Map<ContactAccount, Int>)

class ContactsRepo(private val ctx: Context) {
    private val cr get() = ctx.contentResolver
    private val localAccount by lazy {
        if (Build.VERSION.SDK_INT >= 30) ContactAccount(RawContacts.getLocalAccountName(ctx), RawContacts.getLocalAccountType(ctx), null)
        else ContactAccount.DEVICE
    }

    /** Hash of every raw contact's (id, version), or null if the provider could not be read. */
    fun version(): String? {
        val md = MessageDigest.getInstance("SHA-1")
        try {
            cr.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.VERSION),
                "${RawContacts.DELETED} = 0", null, RawContacts._ID)?.use { c ->
                while (c.moveToNext()) md.update("${c.getLong(0)}:${c.getLong(1)};".toByteArray())
            } ?: return null
        } catch (e: RuntimeException) {
            return null
        }
        return md.digest().joinToString("") { "%02x".format(it) }.take(16)
    }

    fun all(withPhotos: Boolean = true): List<Contact> = readAll(withPhotos).orEmpty()

    /** A complete contacts snapshot, or null if the provider could not be read. */
    fun readAll(withPhotos: Boolean = true): List<Contact>? {
        val byId = LinkedHashMap<Long, Builder>()
        try {
            cr.query(Data.CONTENT_URI,
                arrayOf(Data.CONTACT_ID, Data.MIMETYPE, Data.DISPLAY_NAME_PRIMARY, Data.DATA1, Data.DATA2, Data.DATA3,
                    Data.STARRED, Data.PHOTO_THUMBNAIL_URI),
                "${Data.MIMETYPE} IN (?, ?)", arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE),
                "${Data.DISPLAY_NAME_PRIMARY} COLLATE LOCALIZED ASC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val b = byId.getOrPut(id) {
                        Builder(id, c.getString(2) ?: "", c.getInt(6) != 0, c.getString(7))
                    }
                    b.addDetail(c.getString(1), c.getString(3), c.getInt(4), c.getString(5))
                }
            } ?: return null
        } catch (e: RuntimeException) {
            return null
        }
        return byId.values.map { b ->
            Contact(b.id, b.name, b.phones, b.emails, if (withPhotos) b.photo?.let(::thumbnail) else null, b.starred)
        }
    }

    /** The local address book includes contacts with only a name, which the link's phone/email query can omit. */
    internal fun addressBook(selection: ContactSelection? = null): List<Contact> {
        if (selection != null) return readScoped(selection).orEmpty()
        val details = all(withPhotos = false).associateBy { it.id }
        return cr.query(Contacts.CONTENT_URI, arrayOf(Contacts._ID, Contacts.DISPLAY_NAME_PRIMARY, Contacts.STARRED),
            null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = c.getString(1).orEmpty()
                    val starred = c.getInt(2) != 0
                    add(details[id]?.copy(name = name, starred = starred)
                        ?: Contact(id, name, emptyList(), emptyList(), null, starred))
                }
            }
        } ?: details.values.toList()
    }

    internal fun displaySources(): ContactSources {
        val memberships = linkedMapOf(ContactAccount.DEVICE to mutableSetOf<Long>())
        val totalIds = HashSet<Long>()
        fun canonical(account: ContactAccount) = if (account == localAccount) ContactAccount.DEVICE else account
        // Some sync adapters register settings before the account has any contacts.
        val settings = ContactsContract.Settings.CONTENT_URI
        val accountColumns = arrayOf(RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE, RawContacts.DATA_SET)
        runCatching {
            cr.query(settings, accountColumns, null, null, null)?.use { c ->
                while (c.moveToNext()) memberships.getOrPut(canonical(ContactAccount(c.getString(0), c.getString(1), c.getString(2)))) { mutableSetOf() }
            }
        }
        val simSlots = if (Build.VERSION.SDK_INT >= 31) runCatching {
            ContactsContract.SimContacts.getSimAccounts(cr).associate {
                ContactAccount(it.accountName, it.accountType, null) to it.simSlotIndex
            }
        }.getOrDefault(emptyMap()) else emptyMap()
        for (sim in simSlots.keys) memberships.getOrPut(sim) { mutableSetOf() }
        cr.query(RawContacts.CONTENT_URI, accountColumns + RawContacts.CONTACT_ID, ACTIVE_RAW, null, null)?.use { c ->
            while (c.moveToNext()) {
                val account = canonical(ContactAccount(c.getString(0), c.getString(1), c.getString(2)))
                val id = c.getLong(3)
                memberships.getOrPut(account) { mutableSetOf() }.add(id)
                totalIds.add(id)
            }
        } ?: error("Contacts provider unavailable")
        return ContactSources(totalIds.size, memberships.mapValues { it.value.size }, simSlots)
    }

    internal fun readScoped(selection: ContactSelection, withPhotos: Boolean = false): List<Contact>? =
        runCatching { scopedAddressBook(selection, withPhotos) }.getOrNull()

    private fun accountSelection(selection: ContactSelection, args: MutableList<String>): String {
        val accounts = if (ContactAccount.DEVICE in selection.accounts) selection.accounts + localAccount else selection.accounts
        return accounts.joinToString(" OR ", "(", ")") { account ->
            listOf(RawContacts.ACCOUNT_NAME to account.name, RawContacts.ACCOUNT_TYPE to account.type,
                RawContacts.DATA_SET to account.dataSet).joinToString(" AND ", "(", ")") { (column, value) ->
                if (value == null) "$column IS NULL" else {
                    args.add(value)
                    "$column = ?"
                }
            }
        }
    }

    private fun scopedAddressBook(selection: ContactSelection, withPhotos: Boolean): List<Contact>? {
        val args = ArrayList<String>()
        val accountFilter = accountSelection(selection, args)
        val byContact = LinkedHashMap<Long, Builder>()
        val byRaw = LinkedHashMap<Long, Builder>()
        cr.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.CONTACT_ID, RawContacts.DISPLAY_NAME_PRIMARY, RawContacts.STARRED),
            "$ACTIVE_RAW AND $accountFilter", args.toTypedArray(), RawContacts._ID)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(1)
                val name = c.getString(2).orEmpty()
                val builder = byContact.getOrPut(id) { Builder(id, name, c.getInt(3) != 0, null) }
                if (builder.name.isBlank()) builder.name = name
                byRaw[c.getLong(0)] = builder
            }
        } ?: return null
        // Aggregate contacts can contain numbers or names from several accounts. Use only the selected raw rows.
        val photos = HashMap<Long, String>()
        val kinds = if (withPhotos) arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE, Photo.CONTENT_ITEM_TYPE)
            else arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE)
        val detailColumns = arrayOf(Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3)
        val columns = if (withPhotos) detailColumns + Photo.PHOTO else detailColumns
        for (ids in byRaw.keys.chunked(200)) {
            val inScope = "${Data.RAW_CONTACT_ID} IN (${ids.joinToString(",")})"
            cr.query(Data.CONTENT_URI, columns, "$inScope AND ${Data.MIMETYPE} IN (${kinds.joinToString(",") { "?" }})", kinds, Data._ID)?.use { c ->
                while (c.moveToNext()) {
                    val builder = byRaw[c.getLong(0)] ?: continue
                    val kind = c.getString(1)
                    if (kind == Photo.CONTENT_ITEM_TYPE && withPhotos) {
                        if (builder.id !in photos && !c.isNull(5)) {
                            val bytes = c.getBlob(5)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { photos[builder.id] = thumbnail(it) }
                        }
                    } else builder.addDetail(kind, c.getString(2), c.getInt(3), c.getString(4), matchEquivalentNumbers = false)
                }
            } ?: return null
        }
        return byContact.values.map { Contact(it.id, it.name, it.phones, it.emails, photos[it.id], it.starred) }
    }

    /** Resolve only the numbers in a scoped snapshot, with no suffix-only matches across accounts. */
    internal fun scopedNames(contacts: List<Contact>): (String) -> String? {
        val phone = ctx.getSystemService(TelephonyManager::class.java)
        val region = runCatching { phone.networkCountryIso.ifBlank { phone.simCountryIso } }.getOrNull()
            .orEmpty().ifBlank { Locale.getDefault().country }.uppercase(Locale.ROOT)
        fun key(number: String): String? {
            if ('@' in number) return number.trim()
            val network = PhoneNumberUtils.extractNetworkPortion(PhoneNumberUtils.replaceUnicodeDigits(number))
            if (network.isNullOrEmpty()) return null
            if ('*' in network || '#' in network) return network
            return PhoneNumberUtils.formatNumberToE164(network, region) ?: network
        }
        val names = HashMap<String, String>()
        for (contact in contacts) {
            if (contact.name.isBlank()) continue
            for (entry in contact.phones) key(entry.n)?.let { names.putIfAbsent(it, contact.name) }
        }
        return { number -> key(number)?.let(names::get) }
    }

    fun profileName(): String? = cr.query(ContactsContract.Profile.CONTENT_URI,
        arrayOf(Contacts.DISPLAY_NAME_PRIMARY), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    private class Builder(val id: Long, var name: String, val starred: Boolean, val photo: String?) {
        val phones = ArrayList<PhoneEntry>()
        val emails = ArrayList<String>()

        fun addDetail(mime: String?, value: String?, type: Int, label: String?, matchEquivalentNumbers: Boolean = true) {
            if (value == null) return
            when (mime) {
                Phone.CONTENT_ITEM_TYPE -> {
                    // One entry per number however it is written (update() matches numbers the same way).
                    val key = if (matchEquivalentNumbers) numberKey(value) else ""
                    if (phones.none { it.n == value || key.isNotEmpty() && numberKey(it.n) == key }) {
                        phones.add(PhoneEntry(value, PhoneLabels.typeName(type), label))
                    }
                }
                Email.CONTENT_ITEM_TYPE -> if (value !in emails) emails.add(value)
            }
        }
    }

    /** Down-scaled JPEG (≤ 96 px), base64. */
    private fun thumbnail(uri: String): String? = try {
        cr.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it)?.let(::thumbnail) }
    } catch (t: Throwable) {
        null
    }

    private fun thumbnail(bmp: Bitmap): String {
        val scale = 96f / maxOf(bmp.width, bmp.height)
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
            (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 70, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** Star / unstar a contact (Favourites, as in the Phone app). Returns rows changed or -1. */
    fun setStarred(contactId: Long, on: Boolean, dryRun: Boolean = false): Int = try {
        if (dryRun) 0 else cr.update(ContactsContract.Contacts.CONTENT_URI, android.content.ContentValues().apply { put(ContactsContract.Contacts.STARRED, if (on) 1 else 0) },
            "${ContactsContract.Contacts._ID} = ?", arrayOf(contactId.toString()))
    } catch (t: Throwable) {
        android.util.Log.w("Tether", "star refused: ${t.message}"); -1
    }

    fun isStarred(contactId: Long): Boolean? = try {
        cr.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts.STARRED), "${ContactsContract.Contacts._ID} = ?",
            arrayOf(contactId.toString()), null)?.use { if (it.moveToFirst()) it.getInt(0) == 1 else null }
    } catch (t: Throwable) { null }

    /** Debug (adb) clean-up of a throw-away test contact: deletes it only if every number on it is a test number. */
    fun deleteTestContact(contactId: Long): String {
        val c = all(withPhotos = false).firstOrNull { it.id == contactId } ?: return "not found"
        if (c.phones.isEmpty() || c.phones.any { !Regex("""\+?1000000000\d""").matches(it.n.filter { ch -> !ch.isWhitespace() }) }) return "refused: not a test contact"
        val n = cr.delete(ContactsContract.Contacts.CONTENT_URI.buildUpon().appendPath(contactId.toString())
            .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build(), null, null)
        return "deleted $n"
    }

    /** Inserts a device-local contact. Never modifies existing ones. */
    fun add(name: String, phones: List<PhoneEntry>, emails: List<String>, dryRun: Boolean = false): Long {
        val ops = ArrayList<ContentProviderOperation>()
        ops.add(ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            .withValue(RawContacts.ACCOUNT_TYPE, null).withValue(RawContacts.ACCOUNT_NAME, null).build())
        ops.add(ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0)
            .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, name).build())
        for (p in phones) { val k = PhoneLabels.forNew(p.type, p.label)
            ops.add(ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0)
                .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER, p.n).withValue(Phone.TYPE, k.type)
                .withValue(Phone.LABEL, k.label).build()) }
        for (e in emails) ops.add(ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0)
            .withValue(Data.MIMETYPE, Email.CONTENT_ITEM_TYPE).withValue(Email.ADDRESS, e).withValue(Email.TYPE, Email.TYPE_HOME).build())
        if (dryRun) return -ops.size.toLong()
        val res = cr.applyBatch(ContactsContract.AUTHORITY, ops)
        val rawId = res[0].uri?.lastPathSegment?.toLongOrNull() ?: return -1
        cr.query(RawContacts.CONTENT_URI, arrayOf(RawContacts.CONTACT_ID), "${RawContacts._ID} = ?", arrayOf(rawId.toString()), null)?.use {
            if (it.moveToFirst()) return it.getLong(0)
        }
        return -1
    }

    /**
     * Edits an existing contact: sets its name and replaces its phone numbers and e-mail addresses.
     * A contact can be made of several raw contacts (phone, Google, WhatsApp…). Only the writable ones are
     * touched; the new numbers go into the first of them. Returns null on success, otherwise the reason.
     */
    internal fun update(contactId: Long, name: String, phones: List<PhoneEntry>, emails: List<String>,
                        dryRun: Boolean = false, selection: ContactSelection? = null): String? {
        if (contactId < 0 || name.isBlank()) return "missing contact or name"
        val args = mutableListOf(contactId.toString())
        val sourceFilter = selection?.let { " AND ${accountSelection(it, args)}" }.orEmpty()
        val raws = ArrayList<Long>()
        cr.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID),
            "${RawContacts.CONTACT_ID} = ? AND ${RawContacts.DELETED} = 0 AND ${RawContacts.RAW_CONTACT_IS_READ_ONLY} = 0$sourceFilter",
            args.toTypedArray(), RawContacts._ID)?.use { c -> while (c.moveToNext()) raws.add(c.getLong(0)) }
        if (raws.isEmpty()) return "this contact cannot be edited (read-only account)"
        val primary = raws.first()
        val inRaws = "${Data.RAW_CONTACT_ID} IN (${raws.joinToString(",")})"
        val ops = ArrayList<ContentProviderOperation>()
        // Name: replace the structured name of the primary raw contact (the provider re-splits DISPLAY_NAME).
        ops.add(ContentProviderOperation.newDelete(Data.CONTENT_URI)
            .withSelection("${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} = ?", arrayOf(primary.toString(), StructuredName.CONTENT_ITEM_TYPE)).build())
        ops.add(ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.RAW_CONTACT_ID, primary)
            .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, name).build())
        // Phones and e-mails: touch only what changed. A row that stays keeps its raw contact (Google, phone…), its
        // type and its custom label; a removed one is deleted where it lives; a new one goes into the primary.
        data class Row(val id: Long, val mime: String, val value: String, val type: Int, val label: String?)
        val existing = ArrayList<Row>()
        cr.query(Data.CONTENT_URI, arrayOf(Data._ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3), "$inRaws AND ${Data.MIMETYPE} IN (?, ?)",
            arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE), null)?.use { c ->
            while (c.moveToNext()) existing.add(Row(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getInt(3), c.getString(4)))
        }
        val keep = HashSet<Long>()
        for (p in phones) {
            val match = existing.firstOrNull { it.mime == Phone.CONTENT_ITEM_TYPE && it.id !in keep && numberKey(it.value) == numberKey(p.n) && numberKey(p.n).isNotEmpty() }
            if (match != null) {
                keep.add(match.id)
                // Same number: update the text if it was retyped, and the kind only when the user changed it
                // (a custom label stays unless one is sent: PhoneLabels).
                val v = android.content.ContentValues()
                if (match.value != p.n) v.put(Phone.NUMBER, p.n)
                PhoneLabels.forExisting(match.type, match.label, p.type, p.label)?.let { k ->
                    v.put(Phone.TYPE, k.type); if (k.label != null) v.put(Phone.LABEL, k.label) else v.putNull(Phone.LABEL)
                }
                if (v.size() > 0) ops.add(ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                    .withSelection("${Data._ID} = ?", arrayOf(match.id.toString())).withValues(v).build())
            } else {
                val k = PhoneLabels.forNew(p.type, p.label)
                ops.add(ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.RAW_CONTACT_ID, primary)
                    .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER, p.n).withValue(Phone.TYPE, k.type)
                    .withValue(Phone.LABEL, k.label).build())
            }
        }
        for (e in emails) {
            val match = existing.firstOrNull { it.mime == Email.CONTENT_ITEM_TYPE && it.id !in keep && it.value.equals(e, ignoreCase = true) }
            if (match != null) keep.add(match.id)
            else ops.add(ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.RAW_CONTACT_ID, primary)
                .withValue(Data.MIMETYPE, Email.CONTENT_ITEM_TYPE).withValue(Email.ADDRESS, e).withValue(Email.TYPE, Email.TYPE_HOME).build())
        }
        // The same number or address kept in two accounts shows once on the iPhone: a copy whose value is still
        // wanted stays where it is (only values the user removed are deleted).
        val wantedPhones = phones.map { numberKey(it.n) }.filter { it.isNotEmpty() }.toSet()
        val wantedEmails = emails.map { it.lowercase() }.toSet()
        fun wanted(r: Row) = if (r.mime == Phone.CONTENT_ITEM_TYPE) numberKey(r.value) in wantedPhones else r.value.lowercase() in wantedEmails
        for (r in existing) if (r.id !in keep && !wanted(r)) ops.add(ContentProviderOperation.newDelete(Data.CONTENT_URI)
            .withSelection("${Data._ID} = ?", arrayOf(r.id.toString())).build())
        if (dryRun) return null
        cr.applyBatch(ContactsContract.AUTHORITY, ops)
        return null
    }

    /** Name lookup for a number (used for call.state). */
    fun nameFor(number: String): String? = try {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        cr.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (t: Throwable) {
        null
    }

    companion object {
        const val TAG = "Tether"
        private const val ACTIVE_RAW = "${RawContacts.DELETED} = 0 AND ${RawContacts.CONTACT_ID} IS NOT NULL"
    }
}
