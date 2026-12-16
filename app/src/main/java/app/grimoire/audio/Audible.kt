package app.grimoire.audio

import app.grimoire.data.AudioChapter
import app.grimoire.source.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.Base64 as B64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** An Audible store: its country, the Amazon and Audible domains, and its marketplace. */
data class AudibleLocale(val code: String, val label: String, val domain: String, val marketplace: String) {
    val api get() = "https://api.audible.$domain"
}

/** A book of the Audible catalogue or library. */
data class AudibleBook(
    val asin: String,
    val title: String,
    val subtitle: String? = null,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val minutes: Int = 0,
    val cover: String? = null,
    val description: String? = null,
    val series: String? = null,
    val language: String? = null,
    /** Borrowed through Audible Plus (or another subscription), not bought: it leaves the library when the plan ends. */
    val temporary: Boolean = false,
    /** For a temporary book, the day it stops being available (yyyy-MM-dd), when Audible says. */
    val until: String? = null,
)

/** This device, registered with Audible like the official app (see Libation, mkb79/Audible): kept on the device only. */
data class AudibleAccount(
    val locale: String,
    val adpToken: String,
    val privateKey: String,
    val accessToken: String,
    val refreshToken: String,
    val deviceSerial: String,
    val deviceType: String,
    val customerId: String,
    val name: String?,
) {
    fun encode(): String = JSONObject().put("locale", locale).put("adp_token", adpToken).put("device_private_key", privateKey)
        .put("access_token", accessToken).put("refresh_token", refreshToken).put("device_serial", deviceSerial)
        .put("device_type", deviceType).put("customer_id", customerId).put("name", name).toString()

    companion object {
        fun decode(text: String) = JSONObject(text).let { o ->
            AudibleAccount(
                o.getString("locale"), o.getString("adp_token"), o.getString("device_private_key"), o.optString("access_token"),
                o.optString("refresh_token"), o.getString("device_serial"), o.getString("device_type"), o.getString("customer_id"),
                o.optString("name").ifBlank { null },
            )
        }
    }
}

/** A sign-in in progress: the page to show, and what turns its answer into a device registration. */
data class AudibleLogin(val url: String, val locale: AudibleLocale, val serial: String, val verifier: String) {
    val landing get() = "https://www.amazon.${locale.domain}/ap/maplanding"
}

/** A book ready to download: its file's address, the key and iv when it is encrypted (AAXC), its chapters. */
data class AudibleLicense(val url: String, val key: ByteArray?, val iv: ByteArray?, val chapters: List<AudioChapter>, val duration: Long)

/**
 * Audible, as Libation reaches it: the public catalogue (to describe a book), and, signed in, the
 * library and the download of a book (license request, file, voucher for its key).
 */
object Audible {
    val locales = listOf(
        AudibleLocale("fr", "France", "fr", "A2728XDNODOQ8T"),
        AudibleLocale("us", "États-Unis", "com", "AF2M0KC94RCEA"),
        AudibleLocale("uk", "Royaume-Uni", "co.uk", "A2I9A3Q2GNFNGQ"),
        AudibleLocale("de", "Allemagne", "de", "AN7V1F1VY261K"),
        AudibleLocale("ca", "Canada", "ca", "A2CQZ5RBY40XE"),
        AudibleLocale("it", "Italie", "it", "A2N7FU2W2BU2ZC"),
        AudibleLocale("es", "Espagne", "es", "ALMIKO4SZCSAR"),
        AudibleLocale("au", "Australie", "com.au", "AN7EY7DTAW63G"),
        AudibleLocale("jp", "Japon", "co.jp", "A1QAP3MOU4173J"),
        AudibleLocale("in", "Inde", "in", "AJO3FBRUE6J4S"),
        AudibleLocale("br", "Brésil", "com.br", "A10J1VAYUDTYRN"),
    )

    fun locale(code: String?) = locales.firstOrNull { it.code == code } ?: locales.first()

    private const val DEVICE_TYPE = "A2CZJZGLK2JJVM"
    private const val APP_VERSION = "4.60"
    private const val SOFTWARE_VERSION = "46000856"
    private const val OS_VERSION = "26.2"
    const val DOWNLOAD_AGENT = "Audible/671 CFNetwork/1240.0.4 Darwin/20.6.0"
    private const val GROUPS = "contributors,media,product_attrs,product_desc,series"
    /** The library also tells what is bought and what is borrowed (Audible Plus), as Libation reads it. */
    private const val LIBRARY_GROUPS = "$GROUPS,customer_rights,product_plans"
    private val JSON = "application/json".toMediaType()

    val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    // ---- catalogue (no account) ----

    suspend fun search(query: String, locale: AudibleLocale = locales.first()): List<AudibleBook> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val o = getJson("${locale.api}/1.0/catalog/products?keywords=$q&num_results=20&products_sort_by=Relevance&response_groups=$GROUPS&image_sizes=500")
        products(o.optJSONArray("products"))
    }

    suspend fun product(asin: String, locale: AudibleLocale = locales.first()): AudibleBook? = withContext(Dispatchers.IO) {
        runCatching { getJson("${locale.api}/1.0/catalog/products/$asin?response_groups=$GROUPS&image_sizes=500") }
            .getOrNull()?.optJSONObject("product")?.let(::book)?.takeIf { it.title.isNotBlank() }
    }

    fun products(arr: JSONArray?): List<AudibleBook> = List(arr?.length() ?: 0) { arr!!.getJSONObject(it) }.map(::book).filter { it.title.isNotBlank() }

    fun book(o: JSONObject): AudibleBook {
        fun names(key: String) = o.optJSONArray(key)?.let { a -> List(a.length()) { a.getJSONObject(it).optString("name") } }.orEmpty().filter { it.isNotBlank() }
        val series = o.optJSONArray("series")?.optJSONObject(0)?.let { s ->
            s.optString("title").takeIf { it.isNotBlank() }?.let { t -> s.optString("sequence").takeIf { it.isNotBlank() }?.let { "$t, tome $it" } ?: t }
        }
        val images = o.optJSONObject("product_images")
        return AudibleBook(
            asin = o.text("asin").orEmpty(),
            title = o.text("title").orEmpty(),
            subtitle = o.text("subtitle"),
            authors = names("authors"),
            narrators = names("narrators"),
            minutes = o.optInt("runtime_length_min"),
            cover = images?.let { i -> i.keys().asSequence().firstOrNull()?.let { i.optString(it) } },
            description = (o.text("publisher_summary") ?: o.text("merchandising_summary"))?.let(::plain)?.let(::text),
            series = series,
            language = o.text("language"),
            temporary = temporary(o),
            until = until(o),
        )
    }

    /** Libation's rule: `is_ayce` marks a book borrowed through a plan; a right that is not indefinite says the same. */
    private fun temporary(o: JSONObject): Boolean {
        if (o.optBoolean("is_ayce")) return true
        val rights = o.optJSONObject("customer_rights") ?: return false
        return rights.has("is_consumable_indefinitely") && !rights.isNull("is_consumable_indefinitely") && !rights.optBoolean("is_consumable_indefinitely", true)
    }

    /** The end of a borrowed book's rights, or of its subscription plan; far-off dates (2099…) mean none. */
    private fun until(o: JSONObject): String? {
        if (!temporary(o)) return null
        val dates = mutableListOf<String>()
        o.optJSONObject("customer_rights")?.optString("is_consumable_until")?.let { dates += it }
        o.optJSONArray("plans")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { p ->
                if (p.optString("plan_name").contains("ayce", true) || p.optString("plan_name").contains("minerva", true) || p.optBoolean("is_ayce")) dates += p.optString("end_date")
            }
        }
        return dates.map { it.take(10) }.filter { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) && it < "2090" }.minOrNull()
    }

    /** A text field: Audible's JSON nulls (and "null" kept by an older version) are no text. */
    fun text(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else Audible.text(optString(key))

    /** Summaries come in HTML. */
    fun plain(html: String): String = html.replace(Regex("(?i)<br\\s*/?>|</p>"), "\n").replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()

    private fun getJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject {
        val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        client.newCall(request).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw SourceException("Audible a répondu ${r.code}${message(text)}")
            return JSONObject(text)
        }
    }

    private fun message(text: String) = runCatching { JSONObject(text).optString("message") }.getOrNull()?.takeIf { it.isNotBlank() }?.let { " : $it" }.orEmpty()

    // ---- sign-in ----

    /** The Amazon sign-in page for this device; two-step verification and captchas happen there. */
    fun startLogin(locale: AudibleLocale): AudibleLogin {
        val random = SecureRandom()
        val alphabet = ('a'..'z') + ('A'..'Z') + ('0'..'9')
        val serial = (1..40).map { alphabet[random.nextInt(alphabet.size)] }.joinToString("")
        val verifier = b64url(ByteArray(32).also(random::nextBytes))
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val clientId = (serial + "#" + DEVICE_TYPE).toByteArray().joinToString("") { "%02x".format(it) }
        val params = linkedMapOf(
            "openid.oa2.response_type" to "code",
            "openid.oa2.code_challenge_method" to "S256",
            "openid.oa2.code_challenge" to challenge,
            "openid.return_to" to "https://www.amazon.${locale.domain}/ap/maplanding",
            "openid.assoc_handle" to "amzn_audible_ios_${locale.code}",
            "openid.identity" to "http://specs.openid.net/auth/2.0/identifier_select",
            "pageId" to "amzn_audible_ios",
            "accountStatusPolicy" to "P1",
            "openid.claimed_id" to "http://specs.openid.net/auth/2.0/identifier_select",
            "openid.mode" to "checkid_setup",
            "openid.ns.oa2" to "http://www.amazon.com/ap/ext/oauth/2",
            "openid.oa2.client_id" to "device:$clientId",
            "openid.ns.pape" to "http://specs.openid.net/extensions/pape/1.0",
            "marketPlaceId" to locale.marketplace,
            "openid.oa2.scope" to "device_auth_access",
            "forceMobileLayout" to "true",
            "openid.ns" to "http://specs.openid.net/auth/2.0",
            "openid.pape.max_auth_age" to "0",
        )
        val query = params.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        return AudibleLogin("https://www.amazon.${locale.domain}/ap/signin?$query", locale, serial, verifier)
    }

    /** Cookies that spare most captchas, as the official app sends them. */
    fun initCookies(): Map<String, String> {
        val frc = B64.getEncoder().encodeToString(ByteArray(313).also(SecureRandom()::nextBytes)).trimEnd('=')
        val mapMd = JSONObject()
            .put("device_user_dictionary", JSONArray())
            .put("device_registration_data", JSONObject().put("software_version", SOFTWARE_VERSION))
            .put("app_identifier", JSONObject().put("app_version", APP_VERSION).put("bundle_id", "com.audible.iphone"))
        return mapOf(
            "frc" to frc,
            "map-md" to B64.getEncoder().encodeToString(mapMd.toString().toByteArray()).trimEnd('='),
            "amzn-app-id" to "MAPiOSLib/6.0/ToHideRetailLink",
        )
    }

    /** The authorization code in the address Amazon sends back to, once signed in. */
    fun codeIn(url: String): String? = Regex("[?&]openid\\.oa2\\.authorization_code=([^&]+)").find(url)?.groupValues?.get(1)
        ?.let { java.net.URLDecoder.decode(it, "UTF-8") }

    suspend fun register(login: AudibleLogin, code: String): AudibleAccount = withContext(Dispatchers.IO) {
        val clientId = (login.serial + "#" + DEVICE_TYPE).toByteArray().joinToString("") { "%02x".format(it) }
        val body = JSONObject()
            .put("requested_token_type", JSONArray(listOf("bearer", "mac_dms", "website_cookies", "store_authentication_cookie")))
            .put("cookies", JSONObject().put("website_cookies", JSONArray()).put("domain", ".amazon.${login.locale.domain}"))
            .put(
                "registration_data", JSONObject()
                    .put("domain", "Device").put("app_version", APP_VERSION).put("device_serial", login.serial)
                    .put("device_type", DEVICE_TYPE)
                    .put("device_name", "%FIRST_NAME%%FIRST_NAME_POSSESSIVE_STRING%%DUPE_STRATEGY_1ST%Audible for iPhone")
                    .put("os_version", OS_VERSION).put("software_version", SOFTWARE_VERSION).put("device_model", "iPhone").put("app_name", "Audible"),
            )
            .put(
                "auth_data", JSONObject()
                    .put("client_id", clientId).put("authorization_code", code).put("code_verifier", login.verifier)
                    .put("code_algorithm", "SHA-256").put("client_domain", "DeviceLegacy"),
            )
            .put("requested_extensions", JSONArray(listOf("device_info", "customer_info")))
        val request = Request.Builder().url("https://api.amazon.${login.locale.domain}/auth/register").post(body.toString().toRequestBody(JSON)).build()
        client.newCall(request).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw SourceException("Enregistrement refusé par Amazon (${r.code})${message(text)}")
            val success = JSONObject(text).getJSONObject("response").getJSONObject("success")
            val tokens = success.getJSONObject("tokens")
            val ext = success.getJSONObject("extensions")
            val device = ext.getJSONObject("device_info")
            val customer = ext.getJSONObject("customer_info")
            AudibleAccount(
                locale = login.locale.code,
                adpToken = tokens.getJSONObject("mac_dms").getString("adp_token"),
                privateKey = tokens.getJSONObject("mac_dms").getString("device_private_key"),
                accessToken = tokens.getJSONObject("bearer").getString("access_token"),
                refreshToken = tokens.getJSONObject("bearer").getString("refresh_token"),
                deviceSerial = device.optString("device_serial_number", login.serial),
                deviceType = device.optString("device_type", DEVICE_TYPE),
                customerId = customer.getString("user_id"),
                name = customer.optString("given_name").ifBlank { customer.optString("name") }.ifBlank { null },
            )
        }
    }

    /** Removes this device from the Amazon account (best effort: signing out works without it). */
    suspend fun deregister(account: AudibleAccount) = withContext(Dispatchers.IO) {
        runCatching {
            val locale = locale(account.locale)
            val body = JSONObject().put("deregister_all_existing_accounts", false).toString()
            signed(account, "POST", "https://api.amazon.${locale.domain}/auth/deregister", body).close()
        }
    }

    // ---- signed API ----

    private fun signed(account: AudibleAccount, method: String, url: String, body: String = "", headers: Map<String, String> = emptyMap()): okhttp3.Response {
        val u = url.toHttpUrl()
        val path = u.encodedPath + (u.encodedQuery?.let { "?$it" } ?: "")
        val date = OffsetDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS")) + "+00:00Z"
        val data = "$method\n$path\n$date\n$body\n${account.adpToken}"
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey(account.privateKey))
            update(data.toByteArray())
        }.sign()
        val request = Request.Builder().url(u)
            .header("x-adp-token", account.adpToken)
            .header("x-adp-alg", "SHA256withRSA:1.0")
            .header("x-adp-signature", B64.getEncoder().encodeToString(signature) + ":" + date)
            .header("Accept", "application/json")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .method(method, if (method == "GET") null else body.toRequestBody(JSON))
            .build()
        return client.newCall(request).execute()
    }

    private fun signedJson(account: AudibleAccount, method: String, url: String, body: String = "", headers: Map<String, String> = emptyMap()): JSONObject =
        signed(account, method, url, body, headers).use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 401 || r.code == 403) throw SourceException("Audible refuse l'accès (${r.code}) : reconnecte ton compte")
            if (!r.isSuccessful) throw SourceException("Audible a répondu ${r.code}${message(text)}")
            JSONObject(text)
        }

    /** The books of the account, most recently bought first. */
    suspend fun library(account: AudibleAccount): List<AudibleBook> = withContext(Dispatchers.IO) {
        val api = locale(account.locale).api
        val out = mutableListOf<AudibleBook>()
        var page = 1
        while (true) {
            val o = signedJson(account, "GET", "$api/1.0/library?num_results=200&page=$page&response_groups=$LIBRARY_GROUPS&image_sizes=500&sort_by=-PurchaseDate")
            val items = products(o.optJSONArray("items"))
            out += items
            if (items.size < 200 || page >= 50) break
            page++
        }
        out.distinctBy { it.asin }
    }

    /** Asks for a book's file: its address, and the key to decrypt it with. */
    suspend fun license(account: AudibleAccount, asin: String): AudibleLicense = withContext(Dispatchers.IO) {
        val api = locale(account.locale).api
        val body = JSONObject()
            .put("supported_drm_types", JSONArray(listOf("Mpeg", "Adrm")))
            .put("quality", "High")
            .put("consumption_type", "Download")
            .put("response_groups", "last_position_heard,pdf_url,content_reference,chapter_info")
            .toString()
        val headers = mapOf(
            "X-Amzn-RequestId" to UUID.randomUUID().toString().replace("-", "").uppercase(),
            "X-ADP-SW" to "37801821", "X-ADP-Transport" to "WIFI", "X-ADP-LTO" to "120",
            "X-Device-Type-Id" to DEVICE_TYPE, "device_idiom" to "phone",
        )
        val lr = signedJson(account, "POST", "$api/1.0/content/$asin/licenserequest", body, headers).getJSONObject("content_license")
        if (lr.optString("status_code") == "Denied") throw SourceException("Audible refuse ce livre : ${lr.optString("message")}")
        val meta = lr.optJSONObject("content_metadata")
        val url = meta?.optJSONObject("content_url")?.optString("offline_url")?.ifBlank { null } ?: throw SourceException("Pas de fichier à télécharger pour ce livre")
        val info = meta.optJSONObject("chapter_info")
        val chapters = flatten(info?.optJSONArray("chapters"))
        val duration = info?.optLong("runtime_length_ms") ?: 0
        val voucher = lr.optString("license_response").ifBlank { null }
        if (lr.optString("drm_type") == "Adrm" && voucher != null) {
            val (key, iv) = voucher(account.deviceType, account.deviceSerial, account.customerId, lr.optString("asin", asin), voucher)
            AudibleLicense(url, key, iv, chapters, duration)
        } else AudibleLicense(url, null, null, chapters, duration)
    }

    private fun flatten(arr: JSONArray?): List<AudioChapter> {
        val out = mutableListOf<AudioChapter>()
        for (i in 0 until (arr?.length() ?: 0)) {
            val c = arr!!.getJSONObject(i)
            out += AudioChapter(c.optString("title"), c.optLong("start_offset_ms"))
            out += flatten(c.optJSONArray("chapters"))
        }
        return out.sortedBy { it.start }
    }

    /** The book's key and iv, in the license's voucher (AES-CBC under a key derived from the device and the book). */
    fun voucher(deviceType: String, serial: String, customerId: String, asin: String, voucher: String): Pair<ByteArray, ByteArray> {
        val digest = MessageDigest.getInstance("SHA-256").digest((deviceType + serial + customerId + asin).toByteArray(Charsets.US_ASCII))
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(digest.copyOfRange(0, 16), "AES"), IvParameterSpec(digest.copyOfRange(16, 32)))
        val raw = B64.getMimeDecoder().decode(voucher)
        val plain = String(cipher.doFinal(raw.copyOf(raw.size / 16 * 16)), Charsets.UTF_8).trimEnd('\u0000')
        val key = Regex("\"key\"\\s*:\\s*\"([0-9a-fA-F]+)\"").find(plain)?.groupValues?.get(1)
        val iv = Regex("\"iv\"\\s*:\\s*\"([0-9a-fA-F]+)\"").find(plain)?.groupValues?.get(1)
        if (key == null || iv == null) throw SourceException("Clé du livre illisible")
        return hex(key) to hex(iv)
    }

    /** Downloads [url] to [target], reporting the bytes received. */
    fun download(url: String, target: File, progress: (Long, Long) -> Unit) {
        val request = Request.Builder().url(url).header("User-Agent", DOWNLOAD_AGENT).build()
        client.newBuilder().readTimeout(2, TimeUnit.MINUTES).build().newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw SourceException("Téléchargement refusé (${r.code})")
            val body = r.body ?: throw SourceException("Réponse vide")
            val total = body.contentLength()
            var got = 0L
            var last = 0L
            target.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                        if (got - last > 1_000_000) {
                            last = got
                            progress(got, total)
                        }
                    }
                }
            }
            progress(got, total)
        }
    }

    // ---- helpers ----

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun b64url(b: ByteArray) = B64.getUrlEncoder().withoutPadding().encodeToString(b)

    fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** The device's key, PKCS#1 ("BEGIN RSA PRIVATE KEY") wrapped into PKCS#8 for Java. */
    fun privateKey(pem: String): java.security.PrivateKey {
        val der = B64.getMimeDecoder().decode(pem.lines().filterNot { it.startsWith("-----") }.joinToString(""))
        val pkcs8 = if (pem.contains("RSA PRIVATE KEY")) pkcs1To8(der) else der
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
    }

    fun pkcs1To8(pkcs1: ByteArray): ByteArray {
        val algorithm = byteArrayOf(0x30, 0x0D, 0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x01, 0x05, 0x00)
        val version = byteArrayOf(0x02, 0x01, 0x00)
        val octet = byteArrayOf(0x04) + derLength(pkcs1.size) + pkcs1
        val content = version + algorithm + octet
        return byteArrayOf(0x30) + derLength(content.size) + content
    }

    private fun derLength(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        n < 0x10000 -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        else -> byteArrayOf(0x83.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    }
}
