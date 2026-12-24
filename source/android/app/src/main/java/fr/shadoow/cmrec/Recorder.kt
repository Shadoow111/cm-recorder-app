package fr.shadoow.cmrec

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt

/**
 * Capture micro (AudioRecord) -> encodeur AAC (MediaCodec) -> fichiers ADTS.
 *
 * L'ADTS est un flux de trames AAC indépendantes : on change de fichier entre deux trames,
 * donc aucun trou ni doublon entre deux morceaux, et un fichier interrompu (appli tuée)
 * reste lisible jusqu'à sa dernière trame.
 */
class Recorder(
    private val fileFor: (Int) -> File,
    private var seq: Int,
    private val onChunkOpened: (seq: Int) -> Unit,
    private val onChunkClosed: (seq: Int, file: File, startMs: Long) -> Unit,
    private val onError: (String) -> Unit,
    private val chunkMs: Long = 5 * 60_000L,
) {
    companion object {
        const val RATE = 16_000
        private const val TAG = "Recorder"
    }

    @Volatile var level = 0f; private set
    @Volatile private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    /** Le système a coupé notre micro (appel, autre appli prioritaire). */
    fun isSilenced(): Boolean = runCatching {
        record?.activeRecordingConfiguration?.isClientSilenced == true
    }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 4, RATE * 2))
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord", e); return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }
        try { rec.startRecording() } catch (e: Exception) { rec.release(); return false }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { rec.release(); return false }
        record = rec
        running = true
        thread = Thread({ loop(rec) }, "recorder").apply { priority = Thread.MAX_PRIORITY; start() }
        return true
    }

    /** Arrête et ferme le morceau en cours. Bloquant (quelques dizaines de ms). */
    fun stop() {
        running = false
        thread?.join(5_000)
        thread = null
        level = 0f
    }

    /** Numéro du prochain morceau (pour reprendre après une pause). */
    fun nextSeq() = seq

    private fun newCodec(): MediaCodec {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
    }

    private inner class Chunk(val seq: Int) {
        val file = fileFor(seq)
        val startMs = System.currentTimeMillis()
        val out = FileOutputStream(file, false)
        var samples = 0L
        fun close() {
            runCatching { out.fd.sync() }
            out.close()
            onChunkClosed(seq, file, startMs)
        }
    }

    private fun openChunk(): Chunk {
        val c = Chunk(seq++)
        onChunkOpened(c.seq)
        return c
    }

    private var cur: Chunk? = null

    private fun loop(rec: AudioRecord) {
        val info = MediaCodec.BufferInfo()
        val pcm = ByteArray(2048)               // 1024 échantillons = 64 ms
        val chunkSamples = chunkMs * RATE / 1000
        var ptsUs = 0L
        var failure: String? = null
        var codec: MediaCodec? = null

        fun drain(cd: MediaCodec, eos: Boolean) {
            while (true) {
                val idx = cd.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
                if (idx >= 0) {
                    val buf = cd.getOutputBuffer(idx)
                    val c = cur
                    if (buf != null && c != null && info.size > 0 &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val frame = ByteArray(info.size + 7)
                        adtsHeader(frame, info.size + 7)
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.get(frame, 7, info.size)
                        c.out.write(frame)
                    }
                    cd.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                } else if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!eos) return
                }
            }
        }

        try {
            val cd = newCodec()
            codec = cd
            cur = openChunk()
            while (running) {
                val n = rec.read(pcm, 0, pcm.size)
                if (n < 0) { failure = "lecture du micro impossible ($n)"; break }
                if (n == 0) continue
                level = rms(pcm, n)
                var off = 0
                while (off < n) {
                    val idx = cd.dequeueInputBuffer(10_000)
                    if (idx < 0) { drain(cd, false); continue }
                    val ib = cd.getInputBuffer(idx) ?: continue
                    ib.clear()
                    val len = minOf(ib.remaining(), n - off)
                    ib.put(pcm, off, len)
                    cd.queueInputBuffer(idx, 0, len, ptsUs, 0)
                    ptsUs += len / 2 * 1_000_000L / RATE
                    off += len
                }
                drain(cd, false)
                val c = cur ?: break
                c.samples += n / 2
                if (c.samples >= chunkSamples) {
                    c.close()
                    cur = openChunk()
                }
            }
            // fin : on vide l'encodeur dans le morceau courant
            runCatching { rec.stop() }
            val idx = cd.dequeueInputBuffer(50_000)
            if (idx >= 0) {
                cd.queueInputBuffer(idx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drain(cd, true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "boucle", e)
            failure = e.message ?: e.javaClass.simpleName
        } finally {
            runCatching { cur?.close() }
            cur = null
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { rec.release() }
            record = null
            level = 0f
            if (failure != null && running) {
                running = false
                onError(failure)
            }
        }
    }

    private fun rms(b: ByteArray, n: Int): Float {
        var sum = 0.0
        var i = 0
        while (i + 1 < n) {
            val s = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF)).toShort().toDouble()
            sum += s * s
            i += 2
        }
        val r = sqrt(sum / (n / 2).coerceAtLeast(1)) / 32768.0
        // échelle approximativement logarithmique, plus parlante qu'une échelle linéaire
        return (kotlin.math.ln(1 + 60 * r) / kotlin.math.ln(61.0)).toFloat().coerceIn(0f, 1f)
    }

    /** En-tête ADTS : AAC LC, 16 kHz (indice 8), mono. */
    private fun adtsHeader(p: ByteArray, len: Int) {
        val profile = 2; val freqIdx = 8; val chan = 1
        p[0] = 0xFF.toByte()
        p[1] = 0xF1.toByte()
        p[2] = (((profile - 1) shl 6) + (freqIdx shl 2) + (chan shr 2)).toByte()
        p[3] = (((chan and 3) shl 6) + (len shr 11)).toByte()
        p[4] = ((len and 0x7FF) shr 3).toByte()
        p[5] = (((len and 7) shl 5) + 0x1F).toByte()
        p[6] = 0xFC.toByte()
    }
}
