package com.corepack.pet.workspace

import java.util.Locale
import kotlin.math.abs

object Format {
    fun number(v: Double): String {
        val whole = v == Math.floor(v) && abs(v) < 1e15
        val s = if (whole) String.format(Locale.US, "%,d", v.toLong()) else String.format(Locale.US, "%,.2f", v)
        return if (!whole && s.contains('.')) s.trimEnd('0').trimEnd('.') else s
    }

    fun value(v: Double, format: String): String = when (format) {
        "currency_etb" -> "${number(v)} ETB"
        "percent" -> "${number(v)}%"
        else -> number(v)
    }

    fun signed(v: Double, format: String): String {
        val sign = if (v > 0) "+" else if (v < 0) "-" else ""
        return sign + value(abs(v), format)
    }

    /** Raw cell value to display text: whole numbers lose ".0". */
    fun cell(v: Any?): String? = when (v) {
        null -> null
        is Double -> number(v)
        is Number -> v.toString()
        else -> v.toString()
    }
}
