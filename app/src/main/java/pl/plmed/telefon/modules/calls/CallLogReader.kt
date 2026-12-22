package pl.plmed.telefon.modules.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat

/**
 * PL-Med T1: odczyt CallLog.Calls (READ_CALL_LOG). Bez LIMIT w zapytaniu (dostawcy roznych producentow roznie go
 * przyjmuja) - kursor czytany do [limit] wierszy.
 */
class CallLogReader(private val context: Context) {
    fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(
        context, Manifest.permission.READ_CALL_LOG
    ) == PackageManager.PERMISSION_GRANTED

    /** Wiersze z DATE >= [fromMs], od najnowszych, najwyzej [limit]. */
    fun newestSince(fromMs: Long, limit: Int): List<CallLogRow> =
        query("${CallLog.Calls.DATE} >= ?", arrayOf(fromMs.toString()), "${CallLog.Calls.DATE} DESC", limit)

    /** GET /calls/log: rosnaco; bez [sinceMs] - [limit] ostatnich. */
    fun forApi(sinceMs: Long?, limit: Int): List<CallLogRow> =
        if (sinceMs == null) {
            query(null, null, "${CallLog.Calls.DATE} DESC", limit).reversed()
        } else {
            query("${CallLog.Calls.DATE} >= ?", arrayOf(sinceMs.toString()), "${CallLog.Calls.DATE} ASC", limit)
        }

    private fun query(selection: String?, args: Array<String>?, order: String, limit: Int): List<CallLogRow> {
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.TYPE,
            CallLog.Calls.NUMBER,
            CallLog.Calls.NUMBER_PRESENTATION,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
        )
        val rows = ArrayList<CallLogRow>()
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, selection, args, order)?.use { c ->
            val iId = c.getColumnIndexOrThrow(CallLog.Calls._ID)
            val iType = c.getColumnIndexOrThrow(CallLog.Calls.TYPE)
            val iNumber = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
            val iPresentation = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER_PRESENTATION)
            val iDate = c.getColumnIndexOrThrow(CallLog.Calls.DATE)
            val iDuration = c.getColumnIndexOrThrow(CallLog.Calls.DURATION)
            while (rows.size < limit && c.moveToNext()) {
                rows += CallLogRow(
                    logId = c.getLong(iId),
                    type = c.getInt(iType),
                    number = if (c.isNull(iNumber)) null else c.getString(iNumber),
                    presentation = if (c.isNull(iPresentation)) CallLogModel.PRESENTATION_ALLOWED else c.getInt(iPresentation),
                    date = c.getLong(iDate),
                    durationSec = c.getLong(iDuration),
                )
            }
        }
        return rows
    }
}
