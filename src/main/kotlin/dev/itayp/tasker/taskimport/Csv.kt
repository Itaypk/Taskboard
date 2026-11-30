package dev.itayp.tasker.taskimport

/**
 * A small RFC 4180 reader: comma-separated, `"`-quoted fields that may hold commas, doubled quotes
 * and line breaks, CRLF or LF line ends, and an optional UTF-8 byte-order mark. Returns every
 * record, blank ones included, as a list of fields.
 *
 * Hand-rolled rather than a dependency because exports are this simple and the reader is the only
 * piece of a CSV library we'd use.
 */
object Csv {

    fun parse(text: String): List<List<String>> {
        val input = text.removePrefix("﻿")
        val records = mutableListOf<List<String>>()
        var record = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (inQuotes) {
                when {
                    c == '"' && input.getOrNull(i + 1) == '"' -> { field.append('"'); i++ }
                    c == '"' -> inQuotes = false
                    else -> field.append(c)
                }
            } else {
                when (c) {
                    '"' -> inQuotes = true
                    ',' -> { record.add(field.toString()); field.clear() }
                    '\r' -> Unit
                    '\n' -> {
                        record.add(field.toString()); field.clear()
                        records.add(record); record = mutableListOf()
                    }
                    else -> field.append(c)
                }
            }
            i++
        }
        if (inQuotes) throw CsvFormatException("Unterminated quoted field")
        if (field.isNotEmpty() || record.isNotEmpty()) {
            record.add(field.toString())
            records.add(record)
        }
        return records
    }
}

class CsvFormatException(message: String) : RuntimeException(message)
