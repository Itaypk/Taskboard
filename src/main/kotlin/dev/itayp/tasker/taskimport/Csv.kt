package dev.itayp.tasker.taskimport

import java.io.Reader

/**
 * A small RFC 4180 reader: comma-separated, `"`-quoted fields that may hold commas, doubled quotes
 * and line breaks, CRLF or LF line ends, and an optional UTF-8 byte-order mark. Yields one record
 * at a time, blank ones included, so a caller never holds more than the record it's on.
 *
 * Hand-rolled rather than a dependency because exports are this simple and the reader is the only
 * piece of a CSV library we'd use.
 */
object Csv {

    /** The records of [input], read lazily. Throws [CsvFormatException] on an unterminated quote. */
    fun records(input: Reader): Sequence<List<String>> = sequence {
        val reader = input.buffered()
        var record = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var first = true
        while (true) {
            val c = reader.read()
            if (c == -1) break
            val ch = c.toChar()
            when {
                first && ch == '\uFEFF' -> Unit
                inQuotes && ch == '"' -> {
                    // A doubled quote is a literal one; anything else closes the field. Peek without consuming.
                    reader.mark(1)
                    if (reader.read() == '"'.code) field.append('"') else { reader.reset(); inQuotes = false }
                }
                inQuotes -> field.append(ch)
                ch == '"' -> inQuotes = true
                ch == ',' -> { record.add(field.toString()); field.clear() }
                ch == '\r' -> Unit
                ch == '\n' -> {
                    record.add(field.toString()); field.clear()
                    yield(record)
                    record = mutableListOf()
                }
                else -> field.append(ch)
            }
            first = false
        }
        if (inQuotes) throw CsvFormatException("Unterminated quoted field")
        if (field.isNotEmpty() || record.isNotEmpty()) {
            record.add(field.toString())
            yield(record)
        }
    }

    /** All records of [text]; for tests and small inputs. */
    fun parse(text: String): List<List<String>> = records(text.reader()).toList()
}

class CsvFormatException(message: String) : RuntimeException(message)
