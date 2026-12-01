package dev.itayp.tasker.taskimport

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class CsvTest {

    @Test
    fun `reads quoted fields with commas, doubled quotes and line breaks`() {
        val records = Csv.parse("a,\"b, c\",\"say \"\"hi\"\"\"\r\n\"multi\nline\",,x\n")

        assertThat(records).containsExactly(
            listOf("a", "b, c", "say \"hi\""),
            listOf("multi\nline", "", "x"),
        )
    }

    @Test
    fun `drops a byte-order mark and keeps blank records and a last line without a newline`() {
        val records = Csv.parse("﻿h1,h2\n\nv1,v2")

        assertThat(records).containsExactly(listOf("h1", "h2"), listOf(""), listOf("v1", "v2"))
    }

    @Test
    fun `reads lazily, one record at a time`() {
        // A reader that fails past the first line: taking one record must never get there.
        val reader = object : java.io.Reader() {
            private val first = "a,b\n"
            private var pos = 0
            override fun read(buf: CharArray, off: Int, len: Int): Int {
                if (pos >= first.length) throw IllegalStateException("read past the first record")
                buf[off] = first[pos++]
                return 1
            }
            override fun close() = Unit
        }

        assertThat(Csv.records(reader).first()).containsExactly("a", "b")
    }

    @Test
    fun `rejects an unterminated quote`() {
        assertThatThrownBy { Csv.parse("a,\"open\n") }.isInstanceOf(CsvFormatException::class.java)
    }
}
