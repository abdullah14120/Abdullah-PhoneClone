package com.abdullah.phoneclone.core.data

import android.content.ContentProviderOperation
import android.content.Context
import android.provider.ContactsContract
import android.util.Base64
import android.util.Log
import com.abdullah.phoneclone.core.protocol.TransferJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

@Serializable
data class ContactPhoneRecord(val number: String, val type: Int, val label: String? = null)

@Serializable
data class ContactEmailRecord(val address: String, val type: Int, val label: String? = null)

@Serializable
data class ContactRecord(
    val displayName: String,
    val phones: List<ContactPhoneRecord> = emptyList(),
    val emails: List<ContactEmailRecord> = emptyList(),
    val organization: String? = null,
    val title: String? = null,
    val note: String? = null,
    val photoBase64: String? = null
)

class ContactsRepository(private val context: Context) {

    fun countContacts(): Pair<Int, Long> {
        return try {
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts._ID),
                null,
                null,
                null
            )?.use { cursor ->
                val count = cursor.count
                // تقدير تقريبي 4KB لجهة الاتصال الواحدة لعرض الحجم قبل النقل
                count to (count * 4096L)
            } ?: (0 to 0L)
        } catch (_: SecurityException) {
            0 to 0L
        }
    }

    /**
     * يصدّر جميع جهات الاتصال ببث مباشر (سطر JSON لكل جهة اتصال) إلى OutputStream.
     */
    fun streamExport(output: OutputStream) {
        val resolver = context.contentResolver
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))

        val contactsCursor = try {
            resolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.Contacts._ID,
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
                ),
                null,
                null,
                null
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed querying contacts", e)
            null
        } ?: return

        contactsCursor.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
            val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)

            while (cursor.moveToNext()) {
                val contactId = cursor.getString(idIdx) ?: continue
                val displayName = cursor.getString(nameIdx).orEmpty().trim()

                val phones = mutableListOf<ContactPhoneRecord>()
                val emails = mutableListOf<ContactEmailRecord>()
                var org: String? = null
                var title: String? = null
                var note: String? = null
                var photoBase64: String? = null

                resolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    arrayOf(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.Data.DATA1,
                        ContactsContract.Data.DATA2,
                        ContactsContract.Data.DATA3,
                        ContactsContract.Data.DATA4,
                        ContactsContract.Data.DATA15
                    ),
                    "${ContactsContract.Data.CONTACT_ID} = ?",
                    arrayOf(contactId),
                    null
                )?.use { dataCursor ->
                    val mimeIdx = dataCursor.getColumnIndex(ContactsContract.Data.MIMETYPE)
                    val d1Idx = dataCursor.getColumnIndex(ContactsContract.Data.DATA1)
                    val d2Idx = dataCursor.getColumnIndex(ContactsContract.Data.DATA2)
                    val d3Idx = dataCursor.getColumnIndex(ContactsContract.Data.DATA3)
                    val d4Idx = dataCursor.getColumnIndex(ContactsContract.Data.DATA4)
                    val d15Idx = dataCursor.getColumnIndex(ContactsContract.Data.DATA15)

                    while (dataCursor.moveToNext()) {
                        when (dataCursor.getString(mimeIdx)) {
                            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> {
                                val num = dataCursor.getString(d1Idx)?.trim()
                                if (!num.isNullOrEmpty()) {
                                    phones.add(
                                        ContactPhoneRecord(
                                            number = num,
                                            type = dataCursor.getInt(d2Idx),
                                            label = dataCursor.getString(d3Idx)
                                        )
                                    )
                                }
                            }
                            ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> {
                                val mail = dataCursor.getString(d1Idx)?.trim()
                                if (!mail.isNullOrEmpty()) {
                                    emails.add(
                                        ContactEmailRecord(
                                            address = mail,
                                            type = dataCursor.getInt(d2Idx),
                                            label = dataCursor.getString(d3Idx)
                                        )
                                    )
                                }
                            }
                            ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                                org = dataCursor.getString(d1Idx)
                                title = dataCursor.getString(d4Idx)
                            }
                            ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> {
                                note = dataCursor.getString(d1Idx)
                            }
                            ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE -> {
                                if (photoBase64 == null && d15Idx >= 0) {
                                    val blob = dataCursor.getBlob(d15Idx)
                                    if (blob != null && blob.isNotEmpty()) {
                                        photoBase64 = Base64.encodeToString(blob, Base64.NO_WRAP)
                                    }
                                }
                            }
                        }
                    }
                }

                if (displayName.isEmpty() && phones.isEmpty() && emails.isEmpty()) continue

                val record = ContactRecord(
                    displayName = displayName,
                    phones = phones.distinctBy { normalizePhone(it.number) },
                    emails = emails.distinctBy { it.address.lowercase() },
                    organization = org,
                    title = title,
                    note = note,
                    photoBase64 = photoBase64
                )
                writer.write(TransferJson.encodeToString(record))
                writer.newLine()
            }
        }
        writer.flush()
    }

    /**
     * يستورد جهات الاتصال من ملف NDJSON مع منع التكرار ضد الأرقام والأسماء الحالية.
     */
    suspend fun importFromFile(
        file: File,
        onItemImported: (String) -> Unit = {}
    ): Pair<Int, Int> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext 0 to 0

        val existingKeys = loadExistingContactSignatures()
        var succeeded = 0
        var failed = 0

        BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8)).use { reader ->
            reader.lineSequence().forEach { line ->
                if (line.isBlank()) return@forEach
                val contact = runCatching {
                    TransferJson.decodeFromString<ContactRecord>(line)
                }.getOrNull() ?: run {
                    failed++
                    return@forEach
                }

                val sig = buildSignature(contact)
                if (sig in existingKeys) {
                    succeeded++ // موجودة مسبقاً، نتخطاها بنجاح دون تكرار
                    return@forEach
                }

                if (insertSingleContact(contact)) {
                    existingKeys.add(sig)
                    succeeded++
                    onItemImported(contact.displayName.ifEmpty { contact.phones.firstOrNull()?.number.orEmpty() })
                } else {
                    failed++
                }
            }
        }
        succeeded to failed
    }

    private fun insertSingleContact(contact: ContactRecord): Boolean {
        val ops = ArrayList<ContentProviderOperation>()
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build()
        )

        if (contact.displayName.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
                    )
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contact.displayName)
                    .build()
            )
        }

        contact.phones.forEach { phone ->
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
                    )
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone.number)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, phone.type)
                    .withValue(ContactsContract.CommonDataKinds.Phone.LABEL, phone.label)
                    .build()
            )
        }

        contact.emails.forEach { email ->
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE
                    )
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email.address)
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, email.type)
                    .withValue(ContactsContract.CommonDataKinds.Email.LABEL, email.label)
                    .build()
            )
        }

        if (!contact.organization.isNullOrBlank() || !contact.title.isNullOrBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE
                    )
                    .withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, contact.organization)
                    .withValue(ContactsContract.CommonDataKinds.Organization.TITLE, contact.title)
                    .build()
            )
        }

        if (!contact.note.isNullOrBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
                    )
                    .withValue(ContactsContract.CommonDataKinds.Note.NOTE, contact.note)
                    .build()
            )
        }

        if (!contact.photoBase64.isNullOrBlank()) {
            val bytes = runCatching { Base64.decode(contact.photoBase64, Base64.NO_WRAP) }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(
                            ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE
                        )
                        .withValue(ContactsContract.CommonDataKinds.Photo.PHOTO, bytes)
                        .build()
                )
            }
        }

        return try {
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Insert contact failed: ${contact.displayName}", e)
            false
        }
    }

    private fun loadExistingContactSignatures(): HashSet<String> {
        val set = HashSet<String>()
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx).orEmpty().trim().lowercase()
                    val num = normalizePhone(cursor.getString(numIdx).orEmpty())
                    if (num.isNotEmpty()) set.add("$name|$num")
                }
            }
        } catch (_: Exception) {
        }
        return set
    }

    private fun buildSignature(contact: ContactRecord): String {
        val firstNum = contact.phones.firstOrNull()?.number?.let(::normalizePhone).orEmpty()
        return "${contact.displayName.trim().lowercase()}|$firstNum"
    }

    private fun normalizePhone(raw: String): String =
        raw.filter { it.isDigit() || it == '+' }

    companion object {
        private const val TAG = "ContactsRepository"
    }
}
