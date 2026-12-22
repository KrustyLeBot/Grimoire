package app.grimoire.book

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.runtime.collectAsState
import app.grimoire.data.seriesKey
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.grimoire.GrimoireApp
import app.grimoire.reader.Immersive
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.net.URLEncoder
import app.grimoire.suite.topInset
import app.grimoire.suite.topBarInsets
import androidx.compose.foundation.layout.windowInsetsPadding

private const val HOST = "book.grimoire"

@Composable
fun BookReaderScreen(model: BookReaderModel, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as GrimoireApp
    var menu by remember { mutableStateOf(false) }
    var toc by remember { mutableStateOf(false) }
    Immersive(hidden = !menu, keepOn = app.settings.keepScreenOn)
    DisposableEffect(Unit) { onDispose { model.close() } }
    BackHandler {
        when {
            toc -> toc = false
            menu -> menu = false
            model.canReturn -> model.returnBack()
            else -> onBack()
        }
    }

    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val data by app.store.data.collectAsState()
    val read = Books.READ in data.progress[seriesKey(Books.SOURCE, model.id)]?.read.orEmpty()
    val page = when (model.theme) {
        BookTheme.AUTO -> if (dark) PageColors.DARK else PageColors.LIGHT
        BookTheme.LIGHT -> PageColors.LIGHT
        BookTheme.DARK -> PageColors.DARK
        BookTheme.PAPER -> PageColors.PAPER
    }
    Box(Modifier.fillMaxSize().background(Color(android.graphics.Color.parseColor(page.background)))) {
        val epub = model.epub
        when {
            model.error != null -> Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Text(model.error.orEmpty(), textAlign = TextAlign.Center, color = Color(android.graphics.Color.parseColor(page.text)))
                TextButton(onClick = onBack) { Text("Retour") }
            }
            epub == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            else -> BookView(model, epub, page, onTap = { menu = !menu })
        }
        // On a narrow screen the middle of the page, which shows the menu, is a thin strip.
        if (epub != null && !menu) {
            MenuButton(app, Color(android.graphics.Color.parseColor(page.text)), Color(android.graphics.Color.parseColor(page.background))) { menu = true }
        }
        if (epub != null && !menu && model.canReturn) {
            ReturnButton(page, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 16.dp)) { model.returnBack() }
        }

        // The menu follows the app's theme; a Surface gives its texts and icons the matching colour.
        AnimatedVisibility(menu, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Surface(color = colors.surfaceContainer, contentColor = colors.onSurface) {
                Row(Modifier.fillMaxWidth().windowInsetsPadding(topBarInsets()).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
                    Column(Modifier.weight(1f)) {
                        Text(model.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(model.place, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (model.canReturn) IconButton(onClick = { model.returnBack() }) { Icon(Icons.AutoMirrored.Filled.Undo, "Retour au texte") }
                    // Read to 100 %: for a book whose last pages (index, glossary…) will not be read.
                    IconButton(onClick = { model.setRead(!read) }) {
                        if (read) Icon(Icons.Default.DoneAll, "Marqué comme lu : marquer comme non lu", tint = colors.primary)
                        else Icon(Icons.Default.Done, "Marquer comme lu (100 %)")
                    }
                    IconButton(onClick = { toc = true }, enabled = epub?.toc?.isNotEmpty() == true) { Icon(Icons.AutoMirrored.Filled.List, "Table des matières") }
                    IconButton(onClick = { menu = false }) { Icon(Icons.Default.Close, "Fermer le menu") }
                }
            }
        }
        AnimatedVisibility(menu, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Surface(color = colors.surfaceContainer, contentColor = colors.onSurface) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp)) {
                    // Parts and progress: always on their own row, so they fit any width.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { model.previous() }, enabled = model.index > 0) { Icon(Icons.Default.SkipPrevious, "Partie précédente") }
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                if (read) "Lu · 100 % du livre"
                                else "${(model.overall * 100).toInt()} % du livre",
                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            LinearProgressIndicator(progress = { if (read) 1f else model.overall }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                        IconButton(onClick = { model.next() }, enabled = model.index < model.count - 1) { Icon(Icons.Default.SkipNext, "Partie suivante") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(model.paged, { model.setMode(true) }, { Text("Pages", maxLines = 1) })
                            FilterChip(!model.paged, { model.setMode(false) }, { Text("Défilement", maxLines = 1) })
                        }
                        IconButton(onClick = { model.changeTextSize(-1) }) { Icon(Icons.Default.TextDecrease, "Texte plus petit") }
                        IconButton(onClick = { model.changeTextSize(1) }) { Icon(Icons.Default.TextIncrease, "Texte plus grand") }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BookTheme.entries.forEach { t ->
                            FilterChip(model.theme == t, { model.chooseTheme(t) }, { Text(t.label, maxLines = 1) })
                        }
                    }
                }
            }
        }
    }

    if (toc && model.epub != null) {
        AlertDialog(
            onDismissRequest = { toc = false },
            title = { Text("Table des matières") },
            text = {
                val here = model.tocIndex
                val list = rememberLazyListState(initialFirstVisibleItemIndex = ((here ?: 0) - 2).coerceAtLeast(0))
                LazyColumn(Modifier.heightIn(max = 480.dp), state = list) {
                    itemsIndexed(model.epub?.toc.orEmpty()) { i, entry ->
                        val current = i == here
                        // Parts in full, their sections indented and smaller under them.
                        Text(
                            entry.title,
                            style = if (entry.level == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                            fontWeight = if (current) FontWeight.Bold else if (entry.level == 0) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (current) colors.primary else if (entry.level == 0) colors.onSurface else colors.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().clickable { toc = false; model.openToc(entry) }
                                .padding(start = (16 * entry.level.coerceAtMost(3)).dp, top = if (entry.level == 0) 12.dp else 7.dp, bottom = if (entry.level == 0) 6.dp else 7.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { toc = false }) { Text("Fermer") } },
        )
    }
}


/**
 * Shows the menu, as a tap in the middle of the page does, without turning a page. See-through so
 * the text stays readable under it, outlined in the page's text colour so it is still found.
 * Dragged anywhere; its place is kept on this phone, the same for books and for the pages of a
 * manga ([app.grimoire.reader.ReaderScreen]).
 */
@Composable
internal fun MenuButton(app: GrimoireApp, text: Color, background: Color, onClick: () -> Unit) {
    val settings = app.settings
    var x by remember { mutableFloatStateOf(settings.menuButtonX.coerceIn(0f, 1f)) }
    var y by remember { mutableFloatStateOf(settings.menuButtonY.coerceIn(0f, 1f)) }
    // Clear of the status bar even while it is hidden: it can come back over the page.
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(topInset()).safeDrawingPadding().padding(12.dp)) {
        val size = 44.dp
        val density = LocalDensity.current
        val freeX = with(density) { (maxWidth - size).toPx() }.coerceAtLeast(0f)
        val freeY = with(density) { (maxHeight - size).toPx() }.coerceAtLeast(0f)
        Box(
            Modifier
                .offset { IntOffset((x * freeX).roundToInt(), (y * freeY).roundToInt()) }
                .size(size)
                .clip(CircleShape)
                .background(background.copy(alpha = 0.35f))
                .border(1.5.dp, text.copy(alpha = 0.35f), CircleShape)
                .pointerInput(freeX, freeY) {
                    detectDragGestures(onDragEnd = { settings.menuButtonX = x; settings.menuButtonY = y }) { change, drag ->
                        change.consume()
                        if (freeX > 0f) x = (x + drag.x / freeX).coerceIn(0f, 1f)
                        if (freeY > 0f) y = (y + drag.y / freeY).coerceIn(0f, 1f)
                    }
                }
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Menu, "Afficher le menu", tint = text.copy(alpha = 0.55f))
        }
    }
}

/** Back to the text after following a link (a note call): shown until used. */
@Composable
private fun ReturnButton(page: PageColors, modifier: Modifier, onClick: () -> Unit) {
    val text = Color(android.graphics.Color.parseColor(page.text))
    val background = Color(android.graphics.Color.parseColor(page.background))
    Row(
        modifier
            .clip(CircleShape)
            .background(background.copy(alpha = 0.85f))
            .border(1.5.dp, text.copy(alpha = 0.4f), CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.Undo, null, tint = text.copy(alpha = 0.8f))
        Text("Retour au texte", color = text.copy(alpha = 0.9f), style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * The chapter in a WebView, its files served straight from the EPUB (nothing goes to the
 * network). Each chapter is prepared by [Chapter] with the reader's style and script, which lay
 * it out in pages or as one scroll, report the position and turn pages.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BookView(model: BookReaderModel, epub: Epub, page: PageColors, onTap: () -> Unit) {
    val bridge = remember(model) { Bridge(model) }
    bridge.onTap = onTap
    // Read by the WebView's client, created once: the colours must follow the chosen theme.
    bridge.page = page
    AndroidView(
        // Not padded by the system bars: they come and go with the menu, and a resize would
        // shift the pages.
        modifier = Modifier.fillMaxSize().displayCutoutPadding(),
        factory = { context ->
            WebView(context).apply {
                bridge.view = this
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.textZoom = 100
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                addJavascriptInterface(bridge, "Grimoire")
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val url = request.url
                        if (url.host != HOST) return empty()
                        val path = URLDecoder.decode(url.encodedPath.orEmpty().removePrefix("/"), "UTF-8")
                        val bytes = runCatching { epub.open(path)?.use { it.readBytes() } }.getOrNull() ?: return empty()
                        if (path !in epub.spine) return WebResourceResponse(mime(path), null, ByteArrayInputStream(bytes))
                        val source = Chapter.decode(bytes)
                        val html = Chapter.render(source, css(model, bridge.page), script(model, path, epub))
                        val type = if (Chapter.keepsMarkup(source)) mime(path) else "text/html"
                        return WebResourceResponse(type, "utf-8", ByteArrayInputStream(html.toByteArray()))
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url
                        if (url.host == HOST) model.followLink(URLDecoder.decode(url.encodedPath.orEmpty().removePrefix("/"), "UTF-8"), url.fragment)
                        return true
                    }
                }
            }
        },
        update = { view ->
            val wanted = "${model.generation}|${model.index}"
            if (view.tag != wanted) {
                view.tag = wanted
                view.setBackgroundColor(android.graphics.Color.parseColor(page.background))
                view.loadUrl(urlOf(epub.spine[model.index]))
            }
        },
    )
}

private fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

/** What the page's script may call; calls arrive on a WebView thread and are handed to the main one. */
internal class Bridge(private val model: BookReaderModel) {
    private val main = Handler(Looper.getMainLooper())
    var view: WebView? = null
    var onTap: () -> Unit = {}
    @Volatile var page: PageColors = PageColors.LIGHT

    @JavascriptInterface
    fun position(fraction: Float) {
        main.post { model.onPosition(fraction) }
    }

    /** A link inside the part is followed: the place it leaves is kept. */
    @JavascriptInterface
    fun link() {
        main.post { model.rememberPlace() }
    }

    /** The table-of-contents section reached in the part ("" before the first one). */
    @JavascriptInterface
    fun section(id: String) {
        main.post { model.onSection(id.ifEmpty { null }) }
    }

    @JavascriptInterface
    fun next() {
        main.post { model.next() }
    }

    @JavascriptInterface
    fun prev() {
        main.post { model.previous() }
    }

    /** Sides of the screen turn pages in Pages mode; anywhere else shows the menu. */
    @JavascriptInterface
    fun tap(x: Float) {
        main.post {
            when {
                model.paged && x < 0.3f -> view?.evaluateJavascript("grimoire.turn(-1)", null)
                model.paged && x > 0.7f -> view?.evaluateJavascript("grimoire.turn(1)", null)
                else -> onTap()
            }
        }
    }
}

private fun urlOf(path: String) = "https://$HOST/" + path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

private fun mime(path: String) = when (path.substringAfterLast('.').lowercase()) {
    "xhtml", "xht", "xml" -> "application/xhtml+xml"
    "html", "htm" -> "text/html"
    "css" -> "text/css"
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "svg" -> "image/svg+xml"
    "ttf" -> "font/ttf"
    "otf" -> "font/otf"
    "woff" -> "font/woff"
    "woff2" -> "font/woff2"
    else -> "application/octet-stream"
}

private fun css(model: BookReaderModel, page: PageColors): String {
    val common = """
        html, body { margin: 0 !important; padding: 0 !important; background: ${page.background} !important; }
        body { -webkit-text-size-adjust: 100%; }
        #g-flow { box-sizing: border-box; color: ${page.text} !important; font-size: ${model.textSize}px !important;
                  line-height: 1.6 !important; overflow-wrap: break-word; hyphens: auto; text-align: start; }
        #g-flow * { color: inherit !important; background-color: transparent !important; max-width: 100% !important; }
        #g-flow p, #g-flow div, #g-flow span, #g-flow li, #g-flow td, #g-flow blockquote, #g-flow a, #g-flow em, #g-flow i, #g-flow b, #g-flow strong {
                  font-size: inherit !important; line-height: inherit !important; }
        #g-flow sup, #g-flow sub, #g-flow a[role~="doc-noteref"], #g-flow a[*|type~="noteref"] {
                  font-size: 0.7em !important; line-height: 0 !important; vertical-align: super !important; }
        #g-flow sub { vertical-align: sub !important; }
        #g-flow a[role~="doc-noteref"] sup, #g-flow a[*|type~="noteref"] sup { font-size: inherit !important; vertical-align: baseline !important; }
        #g-flow h1 { font-size: 1.6em !important; line-height: 1.3 !important; }
        #g-flow h2 { font-size: 1.35em !important; line-height: 1.3 !important; }
        #g-flow h3 { font-size: 1.2em !important; line-height: 1.3 !important; }
        #g-flow h4, #g-flow h5, #g-flow h6 { font-size: 1.05em !important; line-height: 1.3 !important; }
        #g-flow a[href], #g-flow a[href] * { color: ${page.link} !important; text-decoration: none; }
        #g-flow img, #g-flow svg, #g-flow video { max-width: 100% !important; height: auto !important; }
        #g-end { display: inline-block; width: 1px; height: 1px; }
    """
    val layout = if (model.paged) """
        html, body { height: 100% !important; overflow: hidden !important; }
        #g-flow { position: absolute !important; top: 0; left: 0; margin: 0 !important; padding: 32px 24px !important;
                  column-gap: 48px; column-fill: auto; overflow: hidden !important; }
        #g-flow img, #g-flow svg { object-fit: contain; break-inside: avoid; }
    """ else """
        #g-flow { padding: 24px 20px 8px !important; }
        #g-next { display: block; margin: 24px auto 64px; font: inherit; font-size: 16px; padding: 10px 22px;
                  border-radius: 22px; border: 1px solid ${page.link}; background: transparent; color: ${page.link}; }
        #g-last { text-align: center; margin: 24px 0 64px; opacity: .7; color: ${page.text}; }
    """
    return common + layout
}

/** The reader's part of every chapter. Plain ES5 inside CDATA: chapters are often strict XHTML. */
private fun script(model: BookReaderModel, path: String, epub: Epub): String {
    val config = JSONObject()
        .put("paged", model.paged)
        .put("start", if (path == epub.spine.getOrNull(model.index)) model.start.toDouble() else 0.0)
        .put("last", path == epub.spine.last())
        .put("anchor", if (path == epub.spine.getOrNull(model.index)) model.anchor else null)
        .put("sections", org.json.JSONArray(epub.sectionIds(epub.spine.indexOf(path))))
    return """
(function () {
  var c = $config;
  var flow = document.getElementById('g-flow'), end = document.getElementById('g-end');
  var se = document.scrollingElement || document.documentElement;
  var page = 0, fraction = c.start, shown = false, width = 0, height = 0;
  // Pages: the flow gets the window's size in pixels (measured, not 100vh, which a WebView can
  // read as 0 before its first layout) and is split into one column per screen; turning a page
  // scrolls it by one screen width.
  function layout() {
    width = window.innerWidth; height = window.innerHeight;
    if (!c.paged || width <= 0 || height <= 0) return;
    flow.style.width = width + 'px';
    flow.style.height = height + 'px';
    flow.style.columnWidth = (width - 48) + 'px';
    var media = flow.querySelectorAll('img, svg, video');
    for (var i = 0; i < media.length; i++) {
      media[i].style.maxHeight = (height - 72) + 'px';
      // A cover's wrapper is often height: 100%, which spills it onto an empty second page.
      for (var e = media[i].parentNode; e && e !== flow && e.nodeType === 1; e = e.parentNode) {
        if (e.textContent.replace(/\s/g, '') !== '') break;
        e.style.setProperty('height', 'auto', 'important');
      }
    }
  }
  function count() {
    if (width <= 0) return 1;
    var x = end.getBoundingClientRect().left - flow.getBoundingClientRect().left + flow.scrollLeft;
    var n = Math.floor((x + 1) / width) + 1;
    return isFinite(n) && n > 0 ? n : 1;
  }
  function show(p) { page = p; flow.scrollLeft = p * width; }
  function report() {
    if (c.paged) { var n = count(); fraction = n > 1 ? page / (n - 1) : 1; }
    else { var max = se.scrollHeight - window.innerHeight; fraction = max > 0 ? se.scrollTop / max : 1; }
    if (isFinite(fraction)) Grimoire.position(fraction);
    section();
  }
  // The last table-of-contents section reached: begun on this page or before, or in the top third.
  var reached = null;
  function section() {
    var ids = c.sections || [], found = '';
    for (var i = 0; i < ids.length; i++) {
      var el = target(ids[i]);
      if (!el) continue;
      var r = el.getBoundingClientRect();
      if (c.paged) {
        var x = r.left - flow.getBoundingClientRect().left + flow.scrollLeft;
        if (Math.floor((x + 1) / width) <= page) found = ids[i];
      } else if (r.top <= window.innerHeight / 3) found = ids[i];
    }
    if (found !== reached) { reached = found; Grimoire.section(found); }
  }
  // A link's target inside the part (a note, a section of the table of contents).
  function target(id) {
    if (!id) return null;
    try { id = decodeURIComponent(id); } catch (err) {}
    return document.getElementById(id) || document.getElementsByName(id)[0] || null;
  }
  function goTo(id) {
    var el = target(id);
    if (!el) return false;
    layout();
    if (c.paged) {
      var x = el.getBoundingClientRect().left - flow.getBoundingClientRect().left + flow.scrollLeft;
      show(Math.max(0, Math.min(count() - 1, Math.floor((x + 1) / width))));
    } else {
      se.scrollTop = se.scrollTop + el.getBoundingClientRect().top - 16;
    }
    report();
    return true;
  }
  function go(f) {
    try {
      if (c.anchor && goTo(c.anchor)) { c.anchor = null; return; }
      layout();
      if (c.paged) { var n = count(); show(Math.max(0, Math.min(n - 1, Math.round(f * (n - 1))))); }
      else { se.scrollTop = f * (se.scrollHeight - window.innerHeight); }
      report();
    } finally {
      if (!shown) { shown = true; document.body.style.visibility = 'visible'; }
    }
  }
  window.grimoire = {
    turn: function (d) {
      var n = count(), p = page + d;
      if (p < 0) { Grimoire.prev(); return; }
      if (p >= n) { Grimoire.next(); return; }
      show(p); report();
    }
  };
  document.body.style.visibility = 'hidden';
  if (!c.paged) {
    var tail;
    if (c.last) { tail = document.createElement('p'); tail.id = 'g-last'; tail.textContent = 'Fin du livre'; }
    else {
      tail = document.createElement('button'); tail.id = 'g-next'; tail.textContent = 'Partie suivante';
      tail.addEventListener('click', function (e) { e.stopPropagation(); Grimoire.next(); });
    }
    document.body.appendChild(tail);
    var timer = null;
    window.addEventListener('scroll', function () { if (timer) clearTimeout(timer); timer = setTimeout(report, 250); }, { passive: true });
  }
  document.addEventListener('click', function (e) {
    var t = e.target;
    var a = t && t.closest ? t.closest('a[href]') : null;
    // A link inside this part moves to its target here; one to another part is the app's to open.
    if (a && a.href.split('#')[0] === location.href.split('#')[0]) {
      e.preventDefault();
      if (target(a.hash.slice(1))) { Grimoire.link(); goTo(a.hash.slice(1)); }
      return;
    }
    if (t && t.closest && t.closest('a[href], button')) return;
    Grimoire.tap(e.clientX / window.innerWidth);
  });
  if (c.paged) {
    var x0 = null, y0 = 0;
    document.addEventListener('touchstart', function (e) { x0 = e.touches[0].clientX; y0 = e.touches[0].clientY; }, { passive: true });
    document.addEventListener('touchend', function (e) {
      if (x0 === null) return;
      var dx = e.changedTouches[0].clientX - x0, dy = e.changedTouches[0].clientY - y0; x0 = null;
      if (Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy)) window.grimoire.turn(dx < 0 ? 1 : -1);
    }, { passive: true });
  }
  window.addEventListener('resize', function () {
    if (window.innerWidth !== width || window.innerHeight !== height) go(isFinite(fraction) ? fraction : 0);
  });
  // Waits for the WebView to have a size, and for images and fonts to be laid out.
  var tries = 0;
  function ready() {
    if ((window.innerWidth <= 0 || window.innerHeight <= 0) && tries++ < 100) { setTimeout(ready, 20); return; }
    setTimeout(function () { go(c.start); }, 30);
  }
  if (document.readyState === 'complete') ready(); else window.addEventListener('load', ready);
  setTimeout(function () { if (!shown) go(c.start); }, 2500);
})();
"""
}
