package com.privatevault.player.transfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class SubtitleCodecTest {

    private val sample = "1\r\n00:00:01,000 --> 00:00:02,000\r\n你好，夜匣\r\n\r\n2\r\n00:00:03,000 --> 00:00:04,000\r\n第二句\r\n"

    @Test
    fun utf8WithoutBom_normalizesLineEndings() {
        val output = SubtitleCodec.toUtf8Srt(sample.toByteArray(StandardCharsets.UTF_8))
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\n你好，夜匣\n\n2\n00:00:03,000 --> 00:00:04,000\n第二句\n", String(output, StandardCharsets.UTF_8))
        assertFalse(output.size >= 3 && output[0] == 0xEF.toByte() && output[1] == 0xBB.toByte())
    }

    @Test
    fun utf8Bom_isStripped() {
        val raw = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + sample.toByteArray(StandardCharsets.UTF_8)
        val output = SubtitleCodec.toUtf8Srt(raw)
        val text = String(output, StandardCharsets.UTF_8)
        assertEquals("1\n", text.take(2))
        assertEquals(false, text.startsWith("\uFEFF"))
    }

    @Test
    fun utf16LeWithBom_isDecodedToUtf8() {
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val raw = bom + sample.toByteArray(StandardCharsets.UTF_16LE)
        val output = SubtitleCodec.toUtf8Srt(raw)
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\n你好，夜匣\n\n2\n00:00:03,000 --> 00:00:04,000\n第二句\n", String(output, StandardCharsets.UTF_8))
    }

    @Test
    fun utf16BeWithBom_isDecodedToUtf8() {
        val bom = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        val raw = bom + sample.toByteArray(StandardCharsets.UTF_16BE)
        val output = SubtitleCodec.toUtf8Srt(raw)
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\n你好，夜匣\n\n2\n00:00:03,000 --> 00:00:04,000\n第二句\n", String(output, StandardCharsets.UTF_8))
    }

    @Test
    fun gbkChineseSubtitle_fallsBackToGb18030() {
        val text = "1\r\n00:00:01,000 --> 00:00:05,000\r\n这是 GBK 编码的中文字幕\r\n"
        val raw = text.toByteArray(Charset.forName("GBK"))
        // 该字节序列不是合法 UTF-8，必须走 GB18030 回退。
        val output = SubtitleCodec.toUtf8Srt(raw)
        val decoded = String(output, StandardCharsets.UTF_8)
        assertEquals("1\n00:00:01,000 --> 00:00:05,000\n这是 GBK 编码的中文字幕\n", decoded)
    }

    @Test
    fun emptyOrBlankOrOversizedInput_isRejected() {
        assertThrows(IllegalArgumentException::class.java) { SubtitleCodec.toUtf8Srt(ByteArray(0)) }
        assertThrows(IllegalArgumentException::class.java) {
            SubtitleCodec.toUtf8Srt(" \r\n\r\n ".toByteArray(StandardCharsets.UTF_8))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SubtitleCodec.toUtf8Srt(ByteArray(SubtitleCodec.MAX_INPUT_BYTES + 1) { 'a'.code.toByte() })
        }
    }

    @Test
    fun crOnlyLineEndings_areNormalized() {
        val raw = "1\r00:00:00,000 --> 00:00:01,000\r单行\r".toByteArray(StandardCharsets.UTF_8)
        val output = SubtitleCodec.toUtf8Srt(raw)
        assertArrayEquals("1\n00:00:00,000 --> 00:00:01,000\n单行\n".toByteArray(StandardCharsets.UTF_8), output)
    }
}
