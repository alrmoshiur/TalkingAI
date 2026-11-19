package com.marin.talkingai.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

object AudioTools {
    private const val MAX_SECONDS = 180L

    /**
     * Takes the sound out of an MP4 video (or any audio file) and saves it as
     * an .m4a without re-encoding. Keeps at most the first 3 minutes.
     * Returns the file and its type, or null when there's no sound track.
     */
    suspend fun extractAudio(context: Context, uri: Uri, outDir: File): Pair<File, String>? = withContext(Dispatchers.IO) {
        val type = context.contentResolver.getType(uri).orEmpty()
        val out = File(outDir, "voice_sample.m4a")
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return@withContext null
            val format = ex.getTrackFormat(track)
            ex.selectTrack(track)
            val mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val t = mux.addTrack(format)
            mux.start()
            val buf = ByteBuffer.allocate(1 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = ex.readSampleData(buf, 0)
                if (size < 0 || ex.sampleTime > MAX_SECONDS * 1_000_000) break
                val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, size, ex.sampleTime, flags)
                mux.writeSampleData(t, buf, info)
                ex.advance()
            }
            mux.stop()
            mux.release()
            out to "audio/mp4"
        } catch (e: Exception) {
            // The sound can't be copied into .m4a (unusual format): send an audio file as it is.
            if (type.startsWith("audio/")) {
                val raw = File(outDir, "voice_sample_raw")
                context.contentResolver.openInputStream(uri)?.use { input -> raw.outputStream().use { input.copyTo(it) } }
                raw to type
            } else {
                null
            }
        } finally {
            ex.release()
        }
    }

    /** Records from the microphone into a WAV file until [stop] is called (or [maxSeconds]). */
    class Recorder {
        @Volatile private var stopNow = false
        var onLevel: ((Float) -> Unit)? = null
        private val ui = Handler(Looper.getMainLooper())

        fun stop() {
            stopNow = true
        }

        @SuppressLint("MissingPermission")
        suspend fun record(out: File, maxSeconds: Int = 15): Boolean = withContext(Dispatchers.IO) {
            stopNow = false
            val rate = 16000
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf * 2, 8192))
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return@withContext false
            }
            val bytes = ByteArrayOutputStream()
            val frame = ShortArray(rate / 50)
            val bb = ByteBuffer.allocate(frame.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            try {
                rec.startRecording()
                var n = 0
                while (!stopNow && currentCoroutineContext().isActive && n < maxSeconds * 50) {
                    val r = rec.read(frame, 0, frame.size)
                    if (r <= 0) break
                    var sum = 0.0
                    bb.clear()
                    for (i in 0 until r) {
                        sum += frame[i].toDouble() * frame[i]
                        bb.putShort(frame[i])
                    }
                    bytes.write(bb.array(), 0, r * 2)
                    val level = (sqrt(sum / r) / 4000.0).toFloat().coerceIn(0f, 1f)
                    if (n % 2 == 0) ui.post { onLevel?.invoke(level) }
                    n++
                }
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
                ui.post { onLevel?.invoke(0f) }
            }
            val pcm = bytes.toByteArray()
            if (pcm.size < rate * 2) return@withContext false // less than a second
            ElevenLabs.writeWav(out, pcm, rate)
            true
        }
    }
}
