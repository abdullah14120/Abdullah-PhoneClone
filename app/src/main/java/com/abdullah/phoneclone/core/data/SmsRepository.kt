package com.abdullah.phoneclone.core.data

import android.app.role.RoleManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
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
data class SmsRecord(
    val address: String,
    val body: String,
    val date: Long,
    val dateSent: Long = 0L,
    val type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
    val read: Int = 1,
    val seen: Int = 1,
    val status: Int = -1,
    val subject: String? = null,
    val locked: Int = 0
)

object DefaultSmsRoleHelper {

    fun isDefaultSmsApp(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager?.isRoleHeld(RoleManager.ROLE_SMS) == true
        } else {
            Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
        }
    }

    fun getCurrentDefaultSmsPackage(context: Context): String? =
        Telephony.Sms.getDefaultSmsPackage(context)

    fun createRequestDefaultSmsIntent(context: Context): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
            } else {
                null
            }
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName)
            }
        }
    }

    /**
     * يُعيد المستخدم لاختيار تطبيق الرسائل الأصلي بعد الانتهاء من استعادة الرسائل.
     */
    fun createRestoreDefaultSmsIntent(previousPackage: String?): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                if (!previousPackage.isNullOrBlank()) {
                    putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, previousPackage)
                }
            }
        }
    }
}

class SmsRepository(private val context: Context) {

    fun countMessages(): Pair<Int, Long> {
        return try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID),
                null,
                null,
                null
            )?.use { cursor ->
                val count = cursor.count
                count to (count * 512L)
            } ?: (0 to 0L)
        } catch (_: SecurityException) {
            0 to 0L
        }
    }

    fun streamExport(output: OutputStream) {
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
        val projection = arrayOf(
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.TYPE,
            Telephony.Sms.READ,
            Telephony.Sms.SEEN,
            Telephony.Sms.STATUS,
            Telephony.Sms.SUBJECT,
            Telephony.Sms.LOCKED
        )

        val cursor = try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} ASC"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed querying SMS", e)
            null
        } ?: return

        cursor.use { c ->
            val addrIdx = c.getColumnIndex(Telephony.Sms.ADDRESS)
            val bodyIdx = c.getColumnIndex(Telephony.Sms.BODY)
            val dateIdx = c.getColumnIndex(Telephony.Sms.DATE)
            val dateSentIdx = c.getColumnIndex(Telephony.Sms.DATE_SENT)
            val typeIdx = c.getColumnIndex(Telephony.Sms.TYPE)
            val readIdx = c.getColumnIndex(Telephony.Sms.READ)
            val seenIdx = c.getColumnIndex(Telephony.Sms.SEEN)
            val statusIdx = c.getColumnIndex(Telephony.Sms.STATUS)
            val subjIdx = c.getColumnIndex(Telephony.Sms.SUBJECT)
            val lockedIdx = c.getColumnIndex(Telephony.Sms.LOCKED)

            while (c.moveToNext()) {
                val address = if (addrIdx >= 0) c.getString(addrIdx).orEmpty() else ""
                val body = if (bodyIdx >= 0) c.getString(bodyIdx).orEmpty() else ""
                if (address.isEmpty() && body.isEmpty()) continue

                val record = SmsRecord(
                    address = address,
                    body = body,
                    date = if (dateIdx >= 0) c.getLong(dateIdx) else 0L,
                    dateSent = if (dateSentIdx >= 0) c.getLong(dateSentIdx) else 0L,
                    type = if (typeIdx >= 0) c.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX,
                    read = if (readIdx >= 0) c.getInt(readIdx) else 1,
                    seen = if (seenIdx >= 0) c.getInt(seenIdx) else 1,
                    status = if (statusIdx >= 0) c.getInt(statusIdx) else -1,
                    subject = if (subjIdx >= 0) c.getString(subjIdx) else null,
                    locked = if (lockedIdx >= 0) c.getInt(lockedIdx) else 0
                )
                writer.write(TransferJson.encodeToString(record))
                writer.newLine()
            }
        }
        writer.flush()
    }

    /**
     * يستورد الرسائل النصية. يتطلب أن يكون التطبيق حاملاً لدور ROLE_SMS مؤقتاً.
     */
    suspend fun importFromFile(file: File): Pair<Int, Int> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext 0 to 0
        if (!DefaultSmsRoleHelper.isDefaultSmsApp(context)) {
            Log.w(TAG, "App is not default SMS app; cannot insert SMS")
            return@withContext 0 to 1
        }

        val existingKeys = loadExistingSmsSignatures()
        val batch = ArrayList<ContentValues>(BATCH_SIZE)
        var succeeded = 0
        var failed = 0

        fun flushBatch() {
            if (batch.isEmpty()) return
            try {
                val inserted = context.contentResolver.bulkInsert(
                    Telephony.Sms.CONTENT_URI,
                    batch.toTypedArray()
                )
                succeeded += inserted.coerceAtLeast(0)
            } catch (e: Exception) {
                Log.w(TAG, "bulkInsert SMS failed, falling back individually", e)
                batch.forEach { cv ->
                    runCatching {
                        context.contentResolver.insert(Telephony.Sms.CONTENT_URI, cv)
                        succeeded++
                    }.onFailure { failed++ }
                }
            } finally {
                batch.clear()
            }
        }

        BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8)).use { reader ->
            reader.lineSequence().forEach { line ->
                if (line.isBlank()) return@forEach
                val sms = runCatching { TransferJson.decodeFromString<SmsRecord>(line) }.getOrNull()
                if (sms == null) {
                    failed++
                    return@forEach
                }

                val sig = "${sms.address}|${sms.date}|${sms.type}"
                if (sig in existingKeys) {
                    succeeded++
                    return@forEach
                }
                existingKeys.add(sig)

                batch.add(ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, sms.address)
                    put(Telephony.Sms.BODY, sms.body)
                    put(Telephony.Sms.DATE, sms.date)
                    put(Telephony.Sms.DATE_SENT, sms.dateSent)
                    put(Telephony.Sms.TYPE, sms.type)
                    put(Telephony.Sms.READ, sms.read)
                    put(Telephony.Sms.SEEN, sms.seen)
                    put(Telephony.Sms.STATUS, sms.status)
                    if (sms.subject != null) put(Telephony.Sms.SUBJECT, sms.subject)
                    put(Telephony.Sms.LOCKED, sms.locked)
                })

                if (batch.size >= BATCH_SIZE) {
                    flushBatch()
                }
            }
        }
        flushBatch()
        succeeded to failed
    }

    private fun loadExistingSmsSignatures(): HashSet<String> {
        val set = HashSet<String>()
        try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                null,
                null,
                null
            )?.use { c ->
                val a = c.getColumnIndex(Telephony.Sms.ADDRESS)
                val d = c.getColumnIndex(Telephony.Sms.DATE)
                val t = c.getColumnIndex(Telephony.Sms.TYPE)
                while (c.moveToNext()) {
                    set.add("${c.getString(a).orEmpty()}|${c.getLong(d)}|${c.getInt(t)}")
                }
            }
        } catch (_: Exception) {
        }
        return set
    }

    companion object {
        private const val TAG = "SmsRepository"
        private const val BATCH_SIZE = 100
    }
}
