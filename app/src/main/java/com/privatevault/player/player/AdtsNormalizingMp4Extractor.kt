package com.privatevault.player.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import java.io.ByteArrayOutputStream
import java.io.EOFException

/**
 * Compatibility wrapper around [Mp4Extractor] for MP4-like files whose "mp4a" audio track
 * actually stores ADTS-framed AAC access units, sometimes with several ADTS frames bundled
 * into one MP4 sample.
 *
 * Media3 would otherwise pass those bundled ADTS samples to a raw AAC decoder, which can leave
 * the audio renderer permanently unready and the player stuck in BUFFERING. The wrapper splits
 * such samples into individual raw AAC access units with correct per-frame timestamps.
 * Normal MP4/audio samples are passed through unchanged after the first sample is checked.
 */
@UnstableApi
class AdtsNormalizingMp4Extractor : Extractor {
    private val delegate = Mp4Extractor(0)

    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

    override fun init(output: ExtractorOutput) {
        delegate.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                val downstream = output.track(id, type)
                return if (type == C.TRACK_TYPE_AUDIO) {
                    AdtsNormalizingTrackOutput(downstream)
                } else {
                    downstream
                }
            }

            override fun endTracks() = output.endTracks()

            override fun seekMap(seekMap: SeekMap) = output.seekMap(seekMap)
        })
    }

    override fun read(input: ExtractorInput, positionHolder: PositionHolder): Int =
        delegate.read(input, positionHolder)

    override fun seek(position: Long, timeUs: Long) = delegate.seek(position, timeUs)

    override fun release() = delegate.release()
}

@UnstableApi
class VaultExtractorsFactory : ExtractorsFactory {
    private val defaults = DefaultExtractorsFactory()

    override fun createExtractors(): Array<Extractor> =
        arrayOf<Extractor>(AdtsNormalizingMp4Extractor()) + defaults.createExtractors()

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> =
        arrayOf<Extractor>(AdtsNormalizingMp4Extractor()) +
            defaults.createExtractors(uri, responseHeaders)
}

@UnstableApi
private class AdtsNormalizingTrackOutput(private val downstream: TrackOutput) : TrackOutput {
    private var format: Format? = null
    private var mode = MODE_UNKNOWN
    private var samplesSeen = 0L
    private val pending = ByteArrayOutputStream()

    override fun format(format: Format) {
        this.format = format
        downstream.format(format)
    }

    override fun durationUs(durationUs: Long) {
        downstream.durationUs(durationUs)
    }

    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
    ): Int {
        if (mode == MODE_PASSTHROUGH) {
            return downstream.sampleData(input, length, allowEndOfInput, sampleDataPart)
        }
        if (length == 0) return 0
        val buffer = ByteArray(length)
        var total = 0
        while (total < length) {
            val count = input.read(buffer, total, length - total)
            if (count == C.RESULT_END_OF_INPUT) {
                if (total == 0 && allowEndOfInput) return C.RESULT_END_OF_INPUT
                if (total == 0) throw EOFException()
                break
            }
            if (count == 0) break
            total += count
        }
        if (total > 0) pending.write(buffer, 0, total)
        return total
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (mode == MODE_PASSTHROUGH) {
            downstream.sampleData(data, length, sampleDataPart)
            return
        }
        if (length == 0) return
        pending.write(data.data, data.position, length)
        data.skipBytes(length)
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        val bytes = pending.toByteArray()
        pending.reset()
        samplesSeen += 1
        if (mode == MODE_UNKNOWN) {
            mode = if (parseAdtsFrames(bytes).isNotEmpty()) MODE_ADTS else MODE_PASSTHROUGH
        }
        if (mode == MODE_PASSTHROUGH) {
            if (samplesSeen == 1L) {
                emitUnchanged(bytes, timeUs, flags, size, offset, cryptoData)
            } else {
                downstream.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            }
            return
        }
        val frames = parseAdtsFrames(bytes)
        if (frames.isEmpty()) {
            emitUnchanged(bytes, timeUs, flags, size, offset, cryptoData)
            return
        }
        var firstToEmit = 0
        if (samplesSeen == 1L && frames.size >= 2 && frameContainsEncoderTag(bytes, frames[0])) {
            // Some muxers prepend a small "Lavc..." encoder metadata ADTS frame that is not
            // included in the MP4 sample duration. Emitting it would shift every later frame.
            firstToEmit = 1
        }
        val sampleRate = format?.sampleRate?.takeIf { it > 0 } ?: 44100
        val endFlags = C.BUFFER_FLAG_LAST_SAMPLE or C.BUFFER_FLAG_END_OF_STREAM
        val pba = ParsableByteArray(bytes)
        for (i in firstToEmit until frames.size) {
            val frame = frames[i]
            val payloadSize = frame.length - frame.headerSize
            if (payloadSize <= 0) continue
            val frameIndex = i - firstToEmit
            val ptsUs = timeUs + (frameIndex.toLong() * FRAME_SAMPLE_COUNT * 1_000_000L) / sampleRate
            pba.setLimit(frame.start + frame.length)
            pba.setPosition(frame.start + frame.headerSize)
            downstream.sampleData(pba, payloadSize, TrackOutput.SAMPLE_DATA_PART_MAIN)
            val frameFlags = if (i == frames.lastIndex) {
                flags
            } else {
                flags and endFlags.inv()
            }
            downstream.sampleMetadata(ptsUs, frameFlags, payloadSize, 0, null)
        }
    }

    private fun emitUnchanged(
        bytes: ByteArray,
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        val pba = ParsableByteArray(bytes)
        downstream.sampleData(pba, bytes.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        val reportedSize = if (offset == 0 && size in 1..bytes.size) size else bytes.size
        downstream.sampleMetadata(timeUs, flags, reportedSize, 0, cryptoData)
    }

    private fun parseAdtsFrames(bytes: ByteArray): List<AdtsFrame> {
        if (bytes.size < 7) return emptyList()
        val frames = ArrayList<AdtsFrame>()
        var pos = 0
        while (pos < bytes.size) {
            if (pos + 7 > bytes.size) return emptyList()
            val b0 = bytes[pos].toInt() and 0xFF
            val b1 = bytes[pos + 1].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xF0) != 0xF0) return emptyList()
            if ((b1 and 0x06) != 0) return emptyList()
            val headerSize = if ((b1 and 0x01) == 1) 7 else 9
            if (pos + headerSize > bytes.size) return emptyList()
            val b3 = bytes[pos + 3].toInt() and 0xFF
            val b4 = bytes[pos + 4].toInt() and 0xFF
            val b5 = bytes[pos + 5].toInt() and 0xFF
            val b6 = bytes[pos + 6].toInt() and 0xFF
            val length = ((b3 and 0x03) shl 11) or (b4 shl 3) or (b5 ushr 5)
            if ((b6 and 0x03) != 0) return emptyList()
            if (length < headerSize || pos + length > bytes.size) return emptyList()
            frames.add(AdtsFrame(pos, length, headerSize))
            pos += length
        }
        return frames
    }

    private fun frameContainsEncoderTag(bytes: ByteArray, frame: AdtsFrame): Boolean {
        val payloadStart = frame.start + frame.headerSize
        val payloadEnd = (frame.start + frame.length).coerceAtMost(bytes.size)
        if (payloadEnd - payloadStart < 4) return false
        for (i in payloadStart..payloadEnd - 4) {
            if (bytes[i].toInt() == 'L'.code &&
                bytes[i + 1].toInt() == 'a'.code &&
                bytes[i + 2].toInt() == 'v'.code &&
                bytes[i + 3].toInt() == 'c'.code
            ) {
                return true
            }
        }
        return false
    }

    private data class AdtsFrame(val start: Int, val length: Int, val headerSize: Int)

    private companion object {
        const val MODE_UNKNOWN = 0
        const val MODE_PASSTHROUGH = 1
        const val MODE_ADTS = 2
        const val FRAME_SAMPLE_COUNT = 1024L
    }
}
