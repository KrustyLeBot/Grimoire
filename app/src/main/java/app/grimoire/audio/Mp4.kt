package app.grimoire.audio

import app.grimoire.data.AudioChapter
import java.io.Closeable
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Random access to a file: a [RandomAccessFile], or the channel of a document opened by its uri. */
interface Seekable : Closeable {
    val size: Long
    fun read(pos: Long, n: Int): ByteArray
    fun write(pos: Long, bytes: ByteArray): Unit = throw UnsupportedOperationException()
}

class FileSeekable(private val file: RandomAccessFile) : Seekable {
    override val size get() = file.length()
    override fun read(pos: Long, n: Int): ByteArray {
        val out = ByteArray(n)
        file.seek(pos)
        file.readFully(out)
        return out
    }
    override fun write(pos: Long, bytes: ByteArray) {
        file.seek(pos)
        file.write(bytes)
    }
    override fun close() = file.close()
}

class ChannelSeekable(private val channel: FileChannel, private val owner: Closeable) : Seekable {
    override val size get() = channel.size()
    override fun read(pos: Long, n: Int): ByteArray {
        val buf = ByteBuffer.allocate(n)
        var at = pos
        while (buf.hasRemaining()) {
            val got = channel.read(buf, at)
            if (got < 0) throw java.io.EOFException()
            at += got
        }
        return buf.array()
    }
    override fun close() = owner.close()
}

/** What a file says of itself: its tags, length (ms), chapters and embedded cover. */
data class AudioTags(
    val title: String? = null,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val album: String? = null,
    val description: String? = null,
    val year: String? = null,
    val asin: String? = null,
    val duration: Long = 0,
    val chapters: List<AudioChapter> = emptyList(),
    val cover: ByteArray? = null,
)

/**
 * The MP4 container of .m4b / .m4a / .aaxc files: boxes, iTunes tags, chapters (Nero `chpl` or a
 * QuickTime chapter track), and Audible's AAXC decryption (each audio sample AES-128-CBC with the
 * book's key and iv, its last incomplete block left clear), done in place.
 */
class Mp4(private val src: Seekable) {
    data class Box(val type: String, val start: Long, val size: Long, val header: Int) {
        val body get() = start + header
        val end get() = start + size
    }

    fun boxes(from: Long = 0, to: Long = src.size): List<Box> {
        val out = mutableListOf<Box>()
        var pos = from
        while (pos + 8 <= to) {
            val h = src.read(pos, 8)
            var size = u32(h, 0)
            val type = String(h, 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) {
                size = u64(src.read(pos + 8, 8), 0)
                header = 16
            } else if (size == 0L) size = to - pos
            if (size < header || pos + size > to) break
            out += Box(type, pos, size, header)
            pos += size
        }
        return out
    }

    fun children(box: Box): List<Box> {
        var from = box.body
        if (box.type == "meta") {
            // ISO `meta` is a full box (4 bytes of version and flags); QuickTime's is not.
            val probe = src.read(box.body, 8)
            if (String(probe, 4, 4, Charsets.ISO_8859_1) != "hdlr") from += 4
        }
        if (box.type == "stsd") from += 8
        return boxes(from, box.end)
    }

    fun find(path: String, start: List<Box> = boxes()): Box? {
        var list = start
        var found: Box? = null
        for (name in path.split('/')) {
            found = list.firstOrNull { it.type == name } ?: return null
            list = children(found)
        }
        return found
    }

    private fun body(box: Box): ByteArray = src.read(box.body, (box.size - box.header).toInt())

    // ---- tracks ----

    class Track(
        val id: Int,
        val handler: String,
        val format: String,
        val formatAt: Long,
        val timescale: Long,
        val duration: Long,
        val chapterRefs: List<Int>,
        val sizes: IntArray,
        val offsets: LongArray,
        val deltas: LongArray,
    )

    fun tracks(): List<Track> {
        val moov = find("moov") ?: return emptyList()
        return children(moov).filter { it.type == "trak" }.mapNotNull { trak -> runCatching { track(trak) }.getOrNull() }
    }

    private fun track(trak: Box): Track {
        val kids = children(trak)
        val tkhd = body(kids.first { it.type == "tkhd" })
        val id = (if (tkhd[0].toInt() == 1) u32(tkhd, 20) else u32(tkhd, 12)).toInt()
        val refs = kids.firstOrNull { it.type == "tref" }?.let { tref ->
            children(tref).filter { it.type == "chap" }.flatMap { chap -> body(chap).let { b -> List(b.size / 4) { u32(b, it * 4).toInt() } } }
        }.orEmpty()
        val mdia = kids.first { it.type == "mdia" }
        val mkids = children(mdia)
        val mdhd = body(mkids.first { it.type == "mdhd" })
        val (timescale, duration) = if (mdhd[0].toInt() == 1) u32(mdhd, 20) to u64(mdhd, 24) else u32(mdhd, 12) to u32(mdhd, 16)
        val handler = String(body(mkids.first { it.type == "hdlr" }), 8, 4, Charsets.ISO_8859_1)
        val stbl = find("minf/stbl", mkids) ?: error("no stbl")
        val st = children(stbl)
        val stsd = st.first { it.type == "stsd" }
        val entry = children(stsd).firstOrNull()
        val stsz = body(st.first { it.type == "stsz" })
        val fixed = u32(stsz, 4).toInt()
        val count = u32(stsz, 8).toInt()
        val sizes = IntArray(count) { if (fixed != 0) fixed else u32(stsz, 12 + it * 4).toInt() }
        val chunkOffsets = st.firstOrNull { it.type == "stco" }?.let { b -> body(b).let { d -> LongArray(u32(d, 4).toInt()) { u32(d, 8 + it * 4) } } }
            ?: body(st.first { it.type == "co64" }).let { d -> LongArray(u32(d, 4).toInt()) { u64(d, 8 + it * 8) } }
        val stsc = body(st.first { it.type == "stsc" })
        val runs = List(u32(stsc, 4).toInt()) { i -> u32(stsc, 8 + i * 12).toInt() to u32(stsc, 12 + i * 12).toInt() }
        val offsets = LongArray(count)
        var sample = 0
        for (chunk in chunkOffsets.indices) {
            val perChunk = runs.lastOrNull { it.first <= chunk + 1 }?.second ?: 0
            var at = chunkOffsets[chunk]
            repeat(perChunk) {
                if (sample < count) {
                    offsets[sample] = at
                    at += sizes[sample]
                    sample++
                }
            }
        }
        val stts = body(st.first { it.type == "stts" })
        val deltas = LongArray(count)
        var k = 0
        for (i in 0 until u32(stts, 4).toInt()) {
            val n = u32(stts, 8 + i * 8)
            val delta = u32(stts, 12 + i * 8)
            for (j in 0 until n) if (k < count) deltas[k++] = delta
        }
        return Track(id, handler, entry?.type ?: "", entry?.let { it.start + 4 } ?: -1, timescale, duration, refs, sizes, offsets, deltas)
    }

    // ---- tags ----

    fun tags(): AudioTags {
        val moov = find("moov") ?: return AudioTags()
        val mvhd = find("mvhd", children(moov))?.let(::body)
        val duration = mvhd?.let { d ->
            val (scale, length) = if (d[0].toInt() == 1) u32(d, 20) to u64(d, 24) else u32(d, 12) to u32(d, 16)
            if (scale > 0) length * 1000 / scale else 0
        } ?: 0
        val items = mutableMapOf<String, String>()
        var cover: ByteArray? = null
        val ilst = find("udta/meta/ilst", children(moov)) ?: find("meta/ilst", children(moov))
        ilst?.let { list ->
            for (item in children(list)) {
                val kids = children(item)
                val data = kids.firstOrNull { it.type == "data" } ?: continue
                val bytes = body(data)
                if (bytes.size < 8) continue
                val kind = u32(bytes, 0) and 0xFFFFFF
                val value = bytes.copyOfRange(8, bytes.size)
                val name = if (item.type == "----") kids.firstOrNull { it.type == "name" }?.let { String(body(it), 4, (it.size - it.header - 4).toInt(), Charsets.UTF_8) } ?: continue
                else item.type
                if (name == "covr") {
                    if (cover == null) cover = value
                } else if (kind == 1L || kind == 0L) items[name] = String(value, Charsets.UTF_8).trim('\u0000', ' ')
            }
        }
        val tracks = tracks()
        val chapters = nero(moov).ifEmpty { trackChapters(tracks) }
        fun tag(vararg names: String) = names.firstNotNullOfOrNull { n -> items[n]?.takeIf { it.isNotBlank() } }
        val authors = tag("\u00A9ART", "aART", "\u00A9aut")
        val narrators = tag("\u00A9nrt", "\u00A9wrt", "\u00A9com", "NARRATOR", "narrator")
        return AudioTags(
            title = tag("\u00A9nam", "\u00A9alb"),
            authors = authors?.let(::people).orEmpty(),
            narrators = narrators?.let(::people).orEmpty(),
            album = tag("\u00A9alb"),
            description = tag("ldes", "desc", "\u00A9des", "\u00A9cmt"),
            year = tag("\u00A9day")?.take(4),
            asin = tag("CDEK", "ASIN", "asin", "AUDIBLE_ASIN")?.takeIf { ASIN.matches(it) },
            duration = duration,
            chapters = chapters,
            cover = cover,
        )
    }

    /** Nero chapters: `moov/udta/chpl`, start times in 100 ns. */
    private fun nero(moov: Box): List<AudioChapter> {
        val chpl = find("udta/chpl", children(moov)) ?: return emptyList()
        val d = body(chpl)
        // Version 1 has 4 more bytes before the count.
        val countAt = if (d[0].toInt() == 1) 8 else 4
        if (d.size <= countAt) return emptyList()
        val count = d[countAt].toInt() and 0xFF
        var p = countAt + 1
        val out = mutableListOf<AudioChapter>()
        repeat(count) {
            if (p + 9 > d.size) return out
            val start = u64(d, p) / 10_000
            val len = d[p + 8].toInt() and 0xFF
            out += AudioChapter(String(d, p + 9, len, Charsets.UTF_8), start)
            p += 9 + len
        }
        return out
    }

    /** QuickTime chapters: a text track the audio track points to, one sample per chapter. */
    private fun trackChapters(tracks: List<Track>): List<AudioChapter> {
        val ref = tracks.firstOrNull { it.handler == "soun" }?.chapterRefs?.firstOrNull()
        val text = tracks.firstOrNull { it.id == ref } ?: tracks.firstOrNull { it.handler == "text" } ?: return emptyList()
        if (text.timescale <= 0) return emptyList()
        var t = 0L
        return text.sizes.indices.map { i ->
            val raw = src.read(text.offsets[i], text.sizes[i])
            val len = if (raw.size >= 2) ((raw[0].toInt() and 0xFF) shl 8) or (raw[1].toInt() and 0xFF) else 0
            val bytes = raw.copyOfRange(2, (2 + len).coerceAtMost(raw.size))
            val title = if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) String(bytes, Charsets.UTF_16) else String(bytes, Charsets.UTF_8)
            AudioChapter(title.trim(), t * 1000 / text.timescale).also { t += text.deltas[i] }
        }
    }

    // ---- Audible ----

    /**
     * Decrypts an AAXC file in place with its [key] and [iv] (16 bytes each): the audio track's
     * samples, then its sample entry `aavd` becomes `mp4a` and the file type an ordinary `M4A `,
     * which players accept. [progress] gets the fraction done.
     */
    fun decryptAaxc(key: ByteArray, iv: ByteArray, progress: (Float) -> Unit = {}) {
        val audio = tracks().firstOrNull { it.format == "aavd" } ?: tracks().firstOrNull { it.handler == "soun" } ?: error("Pas de piste audio")
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        val k = SecretKeySpec(key, "AES")
        val n = audio.sizes.size
        var i = 0
        var reported = 0
        while (i < n) {
            // Samples next to each other are read and written together.
            var j = i + 1
            var end = audio.offsets[i] + audio.sizes[i]
            while (j < n && audio.offsets[j] == end && end - audio.offsets[i] < (1 shl 20)) {
                end += audio.sizes[j]
                j++
            }
            val start = audio.offsets[i]
            val buf = src.read(start, (end - start).toInt())
            var at = 0
            for (s in i until j) {
                val blocks = audio.sizes[s] / 16 * 16
                if (blocks > 0) {
                    cipher.init(Cipher.DECRYPT_MODE, k, IvParameterSpec(iv))
                    cipher.doFinal(buf, at, blocks, buf, at)
                }
                at += audio.sizes[s]
            }
            src.write(start, buf)
            i = j
            if (i - reported >= 2000 || i == n) {
                reported = i
                progress(i.toFloat() / n)
            }
        }
        if (audio.format == "aavd") src.write(audio.formatAt, "mp4a".toByteArray(Charsets.ISO_8859_1))
        ordinaryBrand()
    }

    /** `ftyp` says M4A (then M4B, isom): ExoPlayer checks the brand, and does not know Audible's "aax ". */
    fun ordinaryBrand() {
        val ftyp = boxes().firstOrNull { it.type == "ftyp" } ?: return
        val len = (ftyp.size - ftyp.header).toInt()
        val d = body(ftyp)
        "M4A ".toByteArray(Charsets.ISO_8859_1).copyInto(d, 0)
        var p = 8
        var first = true
        while (p + 4 <= len) {
            (if (first) "M4B " else "isom").toByteArray(Charsets.ISO_8859_1).copyInto(d, p)
            first = false
            p += 4
        }
        src.write(ftyp.body, d)
    }

    companion object {
        val ASIN = Regex("^[A-Z0-9]{10}$")

        fun u32(b: ByteArray, at: Int): Long =
            ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

        fun u64(b: ByteArray, at: Int): Long = (u32(b, at) shl 32) or u32(b, at + 4)

        /** "A, B & C" or "A; B" → the names. */
        fun people(raw: String): List<String> =
            raw.split(Regex("""\s*[,;/&]\s*""")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}
