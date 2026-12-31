package com.x7.privateai

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.nio.ByteOrder

private const val RATE = 16000
private const val LIMIT = 120 * RATE

private class NoteSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize() = bytes.size.toLong()
    override fun close() {}
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position !in 0L until bytes.size.toLong()) return -1
        val start = position.toInt()
        val count = minOf(size, bytes.size - start)
        bytes.copyInto(buffer, offset, start, start + count)
        return count
    }
}

fun Dictation.readNote(bytes: ByteArray, cancelled: () -> Boolean): Attachment {
    val pcm = ShortArray(LIMIT + 1)
    val part = ShortArray(30 * RATE)
    try {
        val count = decodeNote(bytes, pcm, cancelled)
        val text = StringBuilder()
        var offset = 0
        var partial = count > LIMIT
        while (offset < minOf(LIMIT, count)) {
            check(!cancelled())
            val n = minOf(part.size, minOf(LIMIT, count) - offset)
            pcm.copyInto(part, 0, offset, offset + n)
            val chunk = recognize(part, n)
            if (chunk.isNotBlank()) text.appendLine(chunk) else if (n >= RATE) partial = true
            offset += n
        }
        check(text.isNotBlank())
        return Attachment.document("Nota de voz", text.toString(), partial).copy(transcript = true)
    } finally {
        pcm.fill(0)
        part.fill(0)
    }
}

private fun decodeNote(bytes: ByteArray, pcm: ShortArray, cancelled: () -> Boolean): Int {
    val source = NoteSource(bytes)
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(source)
        val index = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        extractor.selectTrack(index)
        val format = extractor.getTrackFormat(index)
        val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
        val decoder = MediaCodec.createDecoderByType(mime)
        try {
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            decoder.configure(format, null, null, 0)
            decoder.start()
            var done = false
            var count = 0
            var phase = 0
            var frames = 0
            var sum = 0
            val info = MediaCodec.BufferInfo()
            val until = SystemClock.elapsedRealtime() + 30000
            while (count < pcm.size) {
                check(!cancelled() && SystemClock.elapsedRealtime() < until)
                val input = if (done) -1 else decoder.dequeueInputBuffer(5000)
                if (input >= 0) {
                    val n = extractor.readSampleData(checkNotNull(decoder.getInputBuffer(input)), 0)
                    if (n < 0) {
                        decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        done = true
                    } else {
                        decoder.queueInputBuffer(input, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, 5000)
                if (output < 0) continue
                try {
                    if (info.size > 0) {
                        val fmt = decoder.getOutputFormat(output)
                        val hz = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        require(hz in 8000..192000 && channels in 1..8)
                        require(fmt.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                            == AudioFormat.ENCODING_PCM_16BIT)
                        val data = checkNotNull(decoder.getOutputBuffer(output)).order(ByteOrder.nativeOrder()).asShortBuffer()
                        while (data.remaining() >= channels && count < pcm.size) {
                            var frame = 0
                            repeat(channels) { frame += data.get().toInt() }
                            sum += frame / channels
                            frames++
                            phase += RATE
                            if (phase >= hz) {
                                val sample = (sum / frames).toShort()
                                while (phase >= hz && count < pcm.size) {
                                    pcm[count++] = sample
                                    phase -= hz
                                }
                                frames = 0
                                sum = 0
                            }
                        }
                    }
                } finally { decoder.releaseOutputBuffer(output, false) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            return count
        } finally { decoder.release() }
    } finally { extractor.release(); source.close() }
}
