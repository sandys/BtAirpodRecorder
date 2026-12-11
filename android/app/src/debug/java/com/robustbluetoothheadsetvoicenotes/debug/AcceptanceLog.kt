package com.robustbluetoothheadsetvoicenotes.debug

import android.util.Log

/**
 * Stable machine-parseable log lines: `<KIND> key=value key=value ...` under tag [TAG].
 * Values never contain spaces (replaced by '_'); absent values are `none`.
 * The Python parser is tools/adb-docker/acceptance/parsers.py::parse_acceptance_line.
 */
object AcceptanceLog {
    const val TAG = "BtRecAcceptance"

    fun v(value: Any?): String {
        val text = value?.toString()?.trim().orEmpty()
        return if (text.isEmpty()) "none" else text.replace(Regex("\\s+"), "_")
    }

    fun line(kind: String, vararg pairs: Pair<String, Any?>) {
        val body = pairs.joinToString(" ") { (key, value) -> "$key=${v(value)}" }
        Log.i(TAG, "$kind $body".trim())
    }
}
