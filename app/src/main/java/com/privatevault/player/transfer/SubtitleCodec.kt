package com.privatevault.player.transfer

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 把外挂字幕统一转成 UTF-8 的 SRT 文本：
 * - 支持 UTF-8（含/不含 BOM）、UTF-16 LE/BE（带 BOM）；
 * - 无 BOM 且不是合法 UTF-8 时回退 GB18030（覆盖常见 GBK 字幕）；
 * - 统一换行并去掉开头 BOM；空内容或超过上限时拒绝。
 */
object SubtitleCodec {
    const val MAX_INPUT_BYTES = 4 * 1024 * 1024
    const val MAX_OUTPUT_BYTES = 8 * 1024 * 1024

    fun toUtf8Srt(raw: ByteArray): ByteArray {
        require(raw.isNotEmpty()) { "字幕内容为空" }
        require(raw.size <= MAX_INPUT_BYTES) { "字幕文件过大" }
        val decoded = decode(raw)
        val normalized = decoded
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        require(normalized.isNotBlank()) { "字幕内容为空" }
        val output = normalized.toByteArray(StandardCharsets.UTF_8)
        require(output.size <= MAX_OUTPUT_BYTES) { "字幕转换后过大" }
        return output
    }

    private fun decode(raw: ByteArray): String {
        if (startsWith(raw, 0xEF, 0xBB, 0xBF)) {
            return decodeStrict(raw, 3, raw.size - 3, StandardCharsets.UTF_8)
        }
        if (startsWith(raw, 0xFF, 0xFE)) {
            return decodeStrict(raw, 2, raw.size - 2, StandardCharsets.UTF_16LE)
        }
        if (startsWith(raw, 0xFE, 0xFF)) {
            return decodeStrict(raw, 2, raw.size - 2, StandardCharsets.UTF_16BE)
        }
        return try {
            decodeStrict(raw, 0, raw.size, StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            decodeStrict(raw, 0, raw.size, Charset.forName("GB18030"))
        }
    }

    private fun decodeStrict(raw: ByteArray, offset: Int, length: Int, charset: Charset): String {
        if (length < 0) throw IllegalArgumentException("字幕编码无效")
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(raw, offset, length)).toString()
        } catch (e: Exception) {
            throw IllegalArgumentException("字幕编码无法识别", e)
        }
    }

    private fun startsWith(raw: ByteArray, vararg prefix: Int): Boolean {
        if (raw.size < prefix.size) return false
        for (i in prefix.indices) {
            if ((raw[i].toInt() and 0xff) != prefix[i]) return false
        }
        return true
    }
}
