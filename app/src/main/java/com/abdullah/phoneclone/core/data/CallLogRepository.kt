package com.abdullah.phoneclone.core.data

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteException
import android.provider.CallLog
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
data class CallLogRecord(
    val number: String,
    val type: Int,
    val date: Long,
    val duration: Long,
    val isRead: Int = 1,
    val countryIso: String? = null,
    val cachedName: String? = null
)

class CallLogRepository(private val context: Context) {

    private val safeColumns = arrayOf(
        CallLog.Calls.NUMBER,
        CallLog.Calls.TYPE,
        CallLog.Calls.DATE,
        CallLog.Calls.DURATION,
        CallLog.Calls.IS_READ,
        CallLog.Calls.COUNTRY_ISO,
        CallLog.Calls.CACHED_NAME
    )

    @SuppressLint("MissingPermission")
    fun countCalls(): Pair<Int, Long> {
        return try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls._ID),
                null,
                null,
                null
            )?.use { cursor ->
                val count = cursor.count
                count to (count * 256L)
            } ?: (0 to 0L)
        } catch (_: Exception) {
            0 to 0L
        }
    }

    @SuppressLint("MissingPermission")
    fun streamExport(output: OutputStream) {
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
        val cursor = try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                safeColumns,
                null,
                null,
                "${CallLog.Calls.DATE} ASC"
            )
        } catch (e: SQLiteException) {
            Log.w(TAG, "Standard projection failed, using minimal columns", e)
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                null,
                null,
                null
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed querying CallLog", e)
            null
        } ?: return

        cursor.use { c ->
            val numIdx = c.getColumnIndex(CallLog.Calls.NUMBER)
            val typeIdx = c.getColumnIndex(CallLog.Calls.TYPE)
            val dateIdx = c.getColumnIndex(CallLog.Calls.DATE)
            val durIdx = c.getColumnIndex(CallLog.Calls.DURATION)
            val readIdx = c.getColumnIndex(CallLog.Calls.IS_READ)
            val isoIdx = c.getColumnIndex(CallLog.Calls.COUNTRY_ISO)
            val nameIdx = c.getColumnIndex(CallLog.Calls.CACHED_NAME)

            while (c.moveToNext()) {
                val number = if (numIdx >= 0) c.getString(numIdx).orEmpty() else ""
                if (number.isEmpty()) continue
                val record = CallLogRecord(
                    number = number,
                    type = if (typeIdx >= 0) c.getInt(typeIdx) else CallLog.Calls.INCOMING_TYPE,
                    date = if (dateIdx >= 0) c.getLong(dateIdx) else 0L,
                    duration = if (durIdx >= 0) c.getLong(durIdx) else 0L,
                    isRead = if (readIdx >= 0) c.getInt(readIdx) else 1,
                    countryIso = if (isoIdx >= 0) c.getString(isoIdx) else null,
                    cachedName = if (nameIdx >= 0) c.getString(nameIdx) else null
                )
                writer.write(TransferJson.encodeToString(record))
                writer.newLine()
            }
        }
        writer.flush()
    }

    @SuppressLint("MissingPermission")
    suspend fun importFromFile(file: File): Pair<Int, Int> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext 0 to 0

        val existing = loadExistingSignatures()
        val batch = ArrayList<ContentValues>(BATCH_SIZE)
        var succeeded = 0
        var failed = 0

        fun flush() {
            if (batch.isEmpty()) return
            try {
                val count = context.contentResolver.bulkInsert(CallLog.Calls.CONTENT_URI, batch.toTypedArray())
                succeeded += count.coerceAtLeast(0)
            } catch (e: Exception) {
                Log.w(TAG, "bulkInsert CallLog failed", e)
                failed += batch.size
            } finally {
                batch.clear()
            }
        }

        BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8)).use { reader ->
            reader.lineSequence().forEach { line ->
                if (line.isBlank()) return@forEach
                val call = runCatching { TransferJson.decodeFromString<CallLogRecord>(line) }.getOrNull()
                if (call == null) {
                    failed++
                    return@forEach
                }

                val sig = "${call.number}|${call.date}|${call.type}"
                if (sig in existing) {
                    succeeded++
                    return@forEach
                }
                existing.add(sig)

                batch.add(ContentValues().apply {
                    put(CallLog.Calls.NUMBER, call.number)
                    put(CallLog.Calls.TYPE, call.type)
                    put(CallLog.Calls.DATE, call.date)
                    put(CallLog.Calls.DURATION, call.duration)
                    put(CallLog.Calls.IS_READ, call.isRead)
                    put(CallLog.Calls.NEW, 0)
                    if (!call.countryIso.isNullOrBlank()) put(CallLog.Calls.COUNTRY_ISO, call.countryIso)
                    if (!call.cachedName.isNullOrBlank()) put(CallLog.Calls.CACHED_NAME, call.cachedName)
                })

                if (batch.size >= BATCH_SIZE) flush()
            }
        }
        flush()
        succeeded to failed
    }

    @SuppressLint("MissingPermission")
    private fun loadExistingSignatures(): HashSet<String> {
        val set = HashSet<String>()
        try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE),
                null,
                null,
                null
            )?.use { c ->
                val n = c.getColumnIndex(CallLog.Calls.NUMBER)
                val d = c.getColumnIndex(CallLog.Calls.DATE)
                val t = c.getColumnIndex(CallLog.Calls.TYPE)
                while (c.moveToNext()) {
                    set.add("${c.getString(n).orEmpty()}|${c.getLong(d)}|${c.getInt(t)}")
                }
            }
        } catch (_: Exception) {
        }
        return set
    }

    companion object {
        private const val TAG = "CallLogRepository"
        private const val BATCH_SIZE = 100
    }
}
