package app.grimoire.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class AudioTest {
    private fun fixture(name: String): File {
        val f = File.createTempFile("audio", name)
        f.writeBytes(javaClass.getResourceAsStream("/audio/$name")!!.readBytes())
        return f
    }

    private fun open(f: File, mode: String = "r") = FileSeekable(RandomAccessFile(f, mode))

    @Test
    fun m4bTagsAndChapters() {
        val tags = open(fixture("test.m4b")).use { Mp4(it).tags() }
        assertEquals("Le Livre Test", tags.title)
        assertEquals(listOf("Jeanne Auteur", "Paul Second"), tags.authors)
        assertEquals(listOf("Prologue", "Chapitre 1"), tags.chapters.map { it.title })
        assertEquals(1500L, tags.chapters[1].start)
        assertTrue(tags.duration in 2900..3200)
    }

    @Test
    fun quickTimeChapterTrack() {
        val f = fixture("test.m4b")
        val bytes = f.readBytes()
        // Hide the Nero chapters: the chapter track is read instead.
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("chpl")
        "xxxx".toByteArray().copyInto(bytes, at)
        f.writeBytes(bytes)
        val tags = open(f).use { Mp4(it).tags() }
        assertEquals(listOf("Prologue", "Chapitre 1"), tags.chapters.map { it.title })
        assertTrue(tags.chapters[1].start in 1400..1600)
    }

    @Test
    fun mp3Tags() {
        val tags = open(fixture("test.mp3")).use { Id3.read(it) }
        assertEquals("Le Livre Test", tags.title)
        assertEquals("Jeanne Auteur", tags.authors.first())
        assertEquals(listOf("Prologue", "Chapitre 1"), tags.chapters.map { it.title })
        assertEquals(1500L, tags.chapters[1].start)
    }

    /** An AAXC is made from the fixture (samples encrypted, `aavd` entry), then decrypted back. */
    @Test
    fun aaxcDecryption() {
        val f = fixture("test.m4b")
        val original = f.readBytes()
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (it * 7).toByte() }
        val track = open(f).use { src -> Mp4(src).tracks().first { it.handler == "soun" } }
        val enc = original.copyOf()
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        track.sizes.indices.forEach { i ->
            val n = track.sizes[i] / 16 * 16
            if (n > 0) {
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                cipher.doFinal(enc, track.offsets[i].toInt(), n, enc, track.offsets[i].toInt())
            }
        }
        "aavd".toByteArray().copyInto(enc, track.formatAt.toInt())
        assertTrue(!enc.contentEquals(original))
        f.writeBytes(enc)
        open(f, "rw").use { Mp4(it).decryptAaxc(key, iv) }
        val out = f.readBytes()
        // Everything is back, apart from the file type now saying M4A.
        val ftypEnd = Mp4.u32(original, 0).toInt()
        assertArrayEquals(original.copyOfRange(ftypEnd, original.size), out.copyOfRange(ftypEnd, out.size))
        assertEquals("M4A ", String(out, 8, 4))
        val tags = open(f).use { Mp4(it).tags() }
        assertEquals("Le Livre Test", tags.title)
    }

    @Test
    fun voucher() {
        val plain = """{"key":"000102030405060708090a0b0c0d0e0f","iv":"f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff","refreshDate":"x"}"""
        val digest = MessageDigest.getInstance("SHA-256").digest("A2CZJZGLK2JJVMserialcustomerB000000001".toByteArray())
        val padded = plain.toByteArray().let { it.copyOf((it.size + 15) / 16 * 16) }
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(digest.copyOfRange(0, 16), "AES"), IvParameterSpec(digest.copyOfRange(16, 32)))
        val voucher = Base64.getEncoder().encodeToString(cipher.doFinal(padded))
        val (key, iv) = Audible.voucher("A2CZJZGLK2JJVM", "serial", "customer", "B000000001", voucher)
        assertArrayEquals(ByteArray(16) { it.toByte() }, key)
        assertEquals(0xf0.toByte(), iv[0])
    }

    @Test
    fun pkcs1KeySigns() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        // PKCS#8 holds the PKCS#1 key in its last OCTET STRING: rebuild it and wrap it back.
        val pkcs8 = pair.private.encoded
        val pkcs1 = pkcs8.copyOfRange(pkcs8.size - pkcs1Length(pkcs8), pkcs8.size)
        val pem = "-----BEGIN RSA PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(pkcs1) + "\n-----END RSA PRIVATE KEY-----\n"
        val key = Audible.privateKey(pem)
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update("x".toByteArray()) }.sign()
        assertTrue(Signature.getInstance("SHA256withRSA").apply { initVerify(pair.public); update("x".toByteArray()) }.verify(sig))
    }

    private fun pkcs1Length(pkcs8: ByteArray): Int {
        // The inner key is a SEQUENCE starting after "04 82 hh ll" at the end of the structure.
        for (i in 0 until pkcs8.size - 4) {
            if (pkcs8[i] == 0x04.toByte() && pkcs8[i + 1] == 0x82.toByte()) {
                val n = ((pkcs8[i + 2].toInt() and 0xFF) shl 8) or (pkcs8[i + 3].toInt() and 0xFF)
                if (i + 4 + n == pkcs8.size) return n
            }
        }
        error("no key")
    }

    @Test
    fun catalogueProduct() {
        val o = org.json.JSONObject(
            """{"asin":"B07SC4FK1Y","title":"Le Messie de Dune","authors":[{"name":"Frank Herbert"}],"narrators":[{"name":"Benjamin Jungers"}],
               "runtime_length_min":620,"product_images":{"500":"https://x/y.jpg"},"publisher_summary":"<p>Paul &amp; les Fremen.</p>",
               "series":[{"title":"Dune","sequence":"2"}]}""",
        )
        val b = Audible.book(o)
        assertEquals("Le Messie de Dune", b.title)
        assertEquals("Paul & les Fremen.", b.description)
        assertEquals("Dune, tome 2", b.series)
        assertEquals(620, b.minutes)
        assertNotNull(b.cover)
        assertEquals(b, Audible.book(AudibleSync.encode(b)).copy(series = b.series))
        assertFalse(b.temporary)
    }

    @Test
    fun boughtOrBorrowed() {
        val plus = Audible.book(org.json.JSONObject(
            """{"asin":"B1","title":"Emprunté","is_ayce":true,"customer_rights":{"is_consumable_indefinitely":false,"is_consumable_until":"2027-03-01T00:00:00Z"},
               "plans":[{"plan_name":"AyceRomance","end_date":"2099-12-31T00:00:00Z"}]}""",
        ))
        assertTrue(plus.temporary)
        assertEquals("2027-03-01", plus.until)
        assertEquals(plus, Audible.book(AudibleSync.encode(plus)))
        val rights = Audible.book(org.json.JSONObject("""{"asin":"B2","title":"Sans date","customer_rights":{"is_consumable_indefinitely":false}}"""))
        assertTrue(rights.temporary)
        assertNull(rights.until)
        val bought = Audible.book(org.json.JSONObject("""{"asin":"B3","title":"Acheté","is_ayce":false,"customer_rights":{"is_consumable_indefinitely":true,"is_consumable_until":null}}"""))
        assertFalse(bought.temporary)
        assertNull(bought.until)
        val bare = Audible.book(org.json.JSONObject("""{"asin":"B4","title":"Sans résumé","publisher_summary":null,"merchandising_summary":null,"subtitle":null}"""))
        assertNull(bare.description)
        assertNull(bare.subtitle)
        assertNull(Audible.book(AudibleSync.encode(bare.copy(description = "null"))).description)
    }

    @Test
    fun loginUrlAndCode() {
        val login = Audible.startLogin(Audible.locale("fr"))
        assertTrue(login.url.startsWith("https://www.amazon.fr/ap/signin?"))
        assertTrue(login.url.contains("marketPlaceId=A2728XDNODOQ8T"))
        assertEquals("ABC+/", Audible.codeIn("https://www.amazon.fr/ap/maplanding?openid.mode=id_res&openid.oa2.authorization_code=ABC%2B%2F&x=1"))
    }
}
