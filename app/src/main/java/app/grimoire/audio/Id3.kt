package app.grimoire.audio

import app.grimoire.data.AudioChapter

/** ID3v2.3 / 2.4 tags of an MP3: title, people, comment, cover, length (TLEN) and chapters (CHAP). */
object Id3 {
    fun read(src: Seekable): AudioTags {
        if (src.size < 10) return AudioTags()
        val h = src.read(0, 10)
        if (String(h, 0, 3, Charsets.ISO_8859_1) != "ID3") return AudioTags()
        val major = h[3].toInt()
        if (major < 3) return AudioTags()
        val size = syncsafe(h, 6).toInt()
        val d = src.read(10, size.coerceAtMost((src.size - 10).toInt()))
        var p = if (h[5].toInt() and 0x40 != 0) 4 + (if (major == 4) syncsafe(d, 0).toInt() - 4 else Mp4.u32(d, 0).toInt()) else 0
        val text = mutableMapOf<String, String>()
        var cover: ByteArray? = null
        val chapters = mutableListOf<AudioChapter>()
        while (p + 10 <= d.size) {
            val id = String(d, p, 4, Charsets.ISO_8859_1)
            if (!id.all { it.isLetterOrDigit() }) break
            val len = (if (major == 4) syncsafe(d, p + 4) else Mp4.u32(d, p + 4)).toInt()
            val start = p + 10
            if (len <= 0 || start + len > d.size) break
            val f = d.copyOfRange(start, start + len)
            when {
                id == "APIC" -> if (cover == null) cover = picture(f)
                id == "CHAP" -> chapter(f, major)?.let { chapters += it }
                id == "COMM" -> if (f.size > 4) text.putIfAbsent("COMM", afterDescription(f))
                id.startsWith("T") && id != "TXXX" -> text[id] = decode(f[0].toInt(), f, 1, f.size).trim('\u0000', ' ')
            }
            p = start + len
        }
        return AudioTags(
            title = text["TIT2"] ?: text["TALB"],
            authors = (text["TPE1"] ?: text["TPE2"])?.let(Mp4::people).orEmpty(),
            narrators = (text["TCOM"] ?: text["TPE3"])?.let(Mp4::people).orEmpty(),
            album = text["TALB"],
            description = text["COMM"],
            year = (text["TDRC"] ?: text["TYER"])?.take(4),
            duration = text["TLEN"]?.toLongOrNull() ?: 0,
            chapters = chapters.sortedBy { it.start },
            cover = cover,
        )
    }

    private fun syncsafe(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0x7F) shl 21) or ((b[at + 1].toLong() and 0x7F) shl 14) or ((b[at + 2].toLong() and 0x7F) shl 7) or (b[at + 3].toLong() and 0x7F)

    private fun decode(enc: Int, b: ByteArray, from: Int, to: Int): String {
        if (from >= to) return ""
        return when (enc) {
            1 -> String(b, from, to - from, Charsets.UTF_16)
            2 -> String(b, from, to - from, Charsets.UTF_16BE)
            3 -> String(b, from, to - from, Charsets.UTF_8)
            else -> String(b, from, to - from, Charsets.ISO_8859_1)
        }
    }

    /** End of a string ending in a terminator of its encoding (two zero bytes in UTF-16). */
    private fun end(enc: Int, b: ByteArray, from: Int): Int {
        if (enc == 1 || enc == 2) {
            var i = from
            while (i + 1 < b.size && !(b[i].toInt() == 0 && b[i + 1].toInt() == 0)) i += 2
            return i
        }
        var i = from
        while (i < b.size && b[i].toInt() != 0) i++
        return i
    }

    private fun term(enc: Int) = if (enc == 1 || enc == 2) 2 else 1

    private fun afterDescription(f: ByteArray): String {
        val enc = f[0].toInt()
        val descEnd = end(enc, f, 4)
        return decode(enc, f, descEnd + term(enc), f.size).trim('\u0000', ' ')
    }

    private fun picture(f: ByteArray): ByteArray? {
        val enc = f[0].toInt()
        val mimeEnd = end(0, f, 1)
        val descEnd = end(enc, f, mimeEnd + 2)
        val from = descEnd + term(enc)
        return if (from < f.size) f.copyOfRange(from, f.size) else null
    }

    private fun chapter(f: ByteArray, major: Int): AudioChapter? {
        val idEnd = end(0, f, 0)
        val p = idEnd + 1
        if (p + 16 > f.size) return null
        val start = Mp4.u32(f, p)
        var q = p + 16
        var title: String? = null
        while (q + 10 <= f.size) {
            val id = String(f, q, 4, Charsets.ISO_8859_1)
            val len = (if (major == 4) syncsafe(f, q + 4) else Mp4.u32(f, q + 4)).toInt()
            if (len <= 0 || q + 10 + len > f.size) break
            if (id == "TIT2") title = decode(f[q + 10].toInt(), f, q + 11, q + 10 + len).trim('\u0000', ' ')
            q += 10 + len
        }
        return AudioChapter(title ?: "", start)
    }
}
