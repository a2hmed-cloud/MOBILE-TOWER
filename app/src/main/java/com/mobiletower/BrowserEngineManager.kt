package com.mobiletower

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class BrowserTabInfo(
    val id: String,
    var title: String,
    var url: String,
    var canGoBack: Boolean = false,
    var canGoForward: Boolean = false,
    var isLoading: Boolean = false,
    var progress: Int = 100
)

data class BookmarkItem(
    val id: String,
    val title: String,
    val url: String
)

data class HistoryItem(
    val title: String,
    val url: String,
    val visitedAt: Long
)

data class DownloadItem(
    val id: String,
    val filename: String,
    val url: String,
    val path: String,
    var sizeBytes: Long,
    var status: String,
    val createdAt: Long
)

object BrowserEngineManager {
    private const val HOME_URL = "https://en.wikipedia.org/wiki/Linux"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioPool = Executors.newCachedThreadPool()
    private val tabs = ConcurrentHashMap<String, WebView>()
    private val tabMeta = ConcurrentHashMap<String, BrowserTabInfo>()
    private val tabOrder = mutableListOf<String>()

    private val bookmarks = mutableListOf<BookmarkItem>()
    private val history = mutableListOf<HistoryItem>()
    private val downloads = mutableListOf<DownloadItem>()

    @Volatile private var appContext: Context? = null
    @Volatile private var hostContainer: FrameLayout? = null
    @Volatile private var activeTabId: String? = null
    @Volatile private var viewportWidth = 1024
    @Volatile private var viewportHeight = 640
    @Volatile private var initialized = false
    @Volatile private var downloadDelegate: ((url: String, filename: String?, userAgent: String?) -> Unit)? = null

    fun setDownloadDelegate(delegate: (url: String, filename: String?, userAgent: String?) -> Unit) {
        downloadDelegate = delegate
    }

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            loadPersistedState()
            if (bookmarks.isEmpty()) {
                bookmarks.addAll(
                    listOf(
                        BookmarkItem("bm-1", "Alpine Linux", "https://alpinelinux.org"),
                        BookmarkItem("bm-2", "Wikipedia", "https://en.wikipedia.org"),
                        BookmarkItem("bm-3", "DuckDuckGo", "https://duckduckgo.com"),
                        BookmarkItem("bm-4", "GitHub", "https://github.com/a2hmed-cloud/MOBILE-TOWER")
                    )
                )
                savePersistedState()
            }
            initialized = true
        }
    }

    fun attachHostContainer(container: FrameLayout) {
        mainHandler.post {
            hostContainer = container
            container.removeAllViews()
            tabOrder.forEach { id ->
                tabs[id]?.let { wv ->
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.layoutParams = FrameLayout.LayoutParams(viewportWidth, viewportHeight)
                    wv.visibility = if (id == activeTabId) View.VISIBLE else View.INVISIBLE
                    container.addView(wv)
                }
            }
            if (tabOrder.isEmpty()) {
                createTabInternal(HOME_URL)
            }
        }
    }

    fun detachHostContainer(container: FrameLayout) {
        mainHandler.post {
            if (hostContainer === container) {
                container.removeAllViews()
                hostContainer = null
            }
        }
    }

    fun getStateJson(): JSONObject {
        val ctx = appContext
        if (tabOrder.isEmpty() && ctx != null) {
            runOnMainSync {
                if (tabOrder.isEmpty()) createTabInternal(HOME_URL)
            }
        }
        val tabsArr = JSONArray()
        synchronized(tabOrder) {
            tabOrder.forEach { id ->
                tabMeta[id]?.let { meta ->
                    tabsArr.put(
                        JSONObject()
                            .put("id", meta.id)
                            .put("title", meta.title)
                            .put("url", meta.url)
                            .put("canGoBack", meta.canGoBack)
                            .put("canGoForward", meta.canGoForward)
                            .put("isLoading", meta.isLoading)
                            .put("progress", meta.progress)
                    )
                }
            }
        }
        val bmArr = JSONArray().apply {
            synchronized(bookmarks) {
                bookmarks.forEach {
                    put(JSONObject().put("id", it.id).put("title", it.title).put("url", it.url))
                }
            }
        }
        val histArr = JSONArray().apply {
            synchronized(history) {
                history.take(50).forEach {
                    put(JSONObject().put("title", it.title).put("url", it.url).put("visitedAt", it.visitedAt))
                }
            }
        }
        val dlArr = JSONArray().apply {
            synchronized(downloads) {
                downloads.take(30).forEach {
                    put(
                        JSONObject()
                            .put("id", it.id)
                            .put("filename", it.filename)
                            .put("url", it.url)
                            .put("path", it.path)
                            .put("sizeBytes", it.sizeBytes)
                            .put("status", it.status)
                            .put("createdAt", it.createdAt)
                    )
                }
            }
        }
        return JSONObject()
            .put("engine", "Android System WebView (Chromium)")
            .put("hostWindowAttached", hostContainer != null)
            .put("activeTabId", activeTabId ?: tabOrder.firstOrNull())
            .put("viewportWidth", viewportWidth)
            .put("viewportHeight", viewportHeight)
            .put("linuxChromiumInstalled", ctx?.let { File(AlpineInstaller.rootfsDir(it), "usr/bin/chromium").exists() || File(AlpineInstaller.rootfsDir(it), "usr/bin/chromium-browser").exists() } ?: false)
            .put("linuxFirefoxInstalled", ctx?.let { File(AlpineInstaller.rootfsDir(it), "usr/bin/firefox").exists() || File(AlpineInstaller.rootfsDir(it), "usr/bin/firefox-esr").exists() } ?: false)
            .put("tabs", tabsArr)
            .put("bookmarks", bmArr)
            .put("history", histArr)
            .put("downloads", dlArr)
    }

    fun createTab(initialUrl: String? = null): JSONObject {
        var createdId = ""
        runOnMainSync {
            createdId = createTabInternal(normalizeUrl(initialUrl ?: HOME_URL))
        }
        return getStateJson().put("createdTabId", createdId)
    }

    fun closeTab(tabId: String): JSONObject {
        runOnMainSync {
            val wv = tabs.remove(tabId)
            tabMeta.remove(tabId)
            synchronized(tabOrder) {
                tabOrder.remove(tabId)
                if (activeTabId == tabId) {
                    activeTabId = tabOrder.firstOrNull()
                }
            }
            if (wv != null) {
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
            if (tabOrder.isEmpty()) {
                createTabInternal(HOME_URL)
            } else {
                updateVisibility()
            }
        }
        return getStateJson()
    }

    fun selectTab(tabId: String): JSONObject {
        runOnMainSync {
            if (tabs.containsKey(tabId)) {
                activeTabId = tabId
                updateVisibility()
            }
        }
        return getStateJson()
    }

    fun navigate(tabId: String?, rawInput: String): JSONObject {
        val url = normalizeUrl(rawInput)
        runOnMainSync {
            val id = tabId?.takeIf { tabs.containsKey(it) } ?: activeTabId ?: createTabInternal(url)
            activeTabId = id
            updateVisibility()
            tabs[id]?.loadUrl(url)
            tabMeta[id]?.let {
                it.url = url
                it.isLoading = true
            }
        }
        return getStateJson()
    }

    fun action(tabId: String?, op: String): JSONObject {
        runOnMainSync {
            val id = tabId?.takeIf { tabs.containsKey(it) } ?: activeTabId
            val wv = id?.let { tabs[it] } ?: return@runOnMainSync
            when (op) {
                "back" -> if (wv.canGoBack()) wv.goBack()
                "forward" -> if (wv.canGoForward()) wv.goForward()
                "reload" -> wv.reload()
                "stop" -> wv.stopLoading()
                "home" -> wv.loadUrl(HOME_URL)
            }
            syncMetaFromWebView(id, wv)
        }
        return getStateJson()
    }

    fun resize(width: Int, height: Int): JSONObject {
        val w = width.coerceIn(360, 1600)
        val h = height.coerceIn(320, 1100)
        runOnMainSync {
            viewportWidth = w
            viewportHeight = h
            tabs.values.forEach { wv ->
                wv.layoutParams = FrameLayout.LayoutParams(w, h)
                wv.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                )
                wv.layout(0, 0, w, h)
            }
        }
        return getStateJson()
    }

    fun addBookmark(title: String, url: String): JSONObject {
        val norm = normalizeUrl(url)
        synchronized(bookmarks) {
            if (bookmarks.none { it.url == norm }) {
                bookmarks.add(BookmarkItem("bm-" + UUID.randomUUID().toString().take(6), title.ifBlank { norm }, norm))
                savePersistedState()
            }
        }
        return getStateJson()
    }

    fun removeBookmark(id: String): JSONObject {
        synchronized(bookmarks) {
            bookmarks.removeAll { it.id == id }
            savePersistedState()
        }
        return getStateJson()
    }

    fun dispatchClick(tabId: String?, x: Float, y: Float) {
        runOnMainSync {
            val wv = resolveWebView(tabId) ?: return@runOnMainSync
            val now = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
            val up = MotionEvent.obtain(now, now + 45, MotionEvent.ACTION_UP, x, y, 0)
            wv.dispatchTouchEvent(down)
            wv.dispatchTouchEvent(up)
            down.recycle()
            up.recycle()
        }
    }

    fun dispatchScroll(tabId: String?, dx: Int, dy: Int) {
        runOnMainSync {
            val wv = resolveWebView(tabId) ?: return@runOnMainSync
            wv.scrollBy(dx, dy)
        }
    }

    fun dispatchTextInput(tabId: String?, text: String, submit: Boolean) {
        runOnMainSync {
            val wv = resolveWebView(tabId) ?: return@runOnMainSync
            val escaped = JSONObject.quote(text)
            val js = """
                (function() {
                  var el = document.activeElement;
                  if (!el || (el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA' && !el.isContentEditable)) return false;
                  var val = $escaped;
                  if (el.isContentEditable) {
                    el.textContent = val;
                  } else {
                    var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                    var setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
                    if (setter) setter.call(el, val); else el.value = val;
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                  }
                  if (${if (submit) "true" else "false"}) {
                    if (el.form) el.form.submit();
                    else el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                  }
                  return true;
                })();
            """.trimIndent()
            wv.evaluateJavascript(js, null)
        }
    }

    fun dispatchKey(tabId: String?, key: String) {
        runOnMainSync {
            val wv = resolveWebView(tabId) ?: return@runOnMainSync
            val escaped = JSONObject.quote(key)
            val codeNum = when (key) {
                "Enter" -> 13
                "Backspace" -> 8
                "Tab" -> 9
                "Escape" -> 27
                "ArrowUp" -> 38
                "ArrowDown" -> 40
                "ArrowLeft" -> 37
                "ArrowRight" -> 39
                else -> 0
            }
            val js = """
                (function() {
                  var el = document.activeElement || document.body;
                  var k = $escaped;
                  if (k === 'Backspace' && el && typeof el.value === 'string') {
                    el.value = el.value.slice(0, -1);
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    return true;
                  }
                  if (k === 'Enter' && el && el.form) {
                    el.form.submit();
                    return true;
                  }
                  if (k.length === 1 && el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA')) {
                    el.value = (el.value || '') + k;
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    return true;
                  }
                  el.dispatchEvent(new KeyboardEvent('keydown', { key: k, keyCode: $codeNum, which: $codeNum, bubbles: true }));
                  el.dispatchEvent(new KeyboardEvent('keyup', { key: k, keyCode: $codeNum, which: $codeNum, bubbles: true }));
                  return true;
                })();
            """.trimIndent()
            wv.evaluateJavascript(js, null)
        }
    }

    fun captureFrameJpeg(tabId: String?): ByteArray? {
        var jpeg: ByteArray? = null
        runOnMainSync {
            val wv = resolveWebView(tabId) ?: return@runOnMainSync
            val w = (wv.width.takeIf { it > 0 } ?: viewportWidth).coerceIn(320, 1600)
            val h = (wv.height.takeIf { it > 0 } ?: viewportHeight).coerceIn(240, 1100)
            if (wv.width != w || wv.height != h) {
                wv.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                )
                wv.layout(0, 0, w, h)
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            wv.draw(canvas)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
            bmp.recycle()
            jpeg = out.toByteArray()
        }
        return jpeg
    }

    private fun resolveWebView(tabId: String?): WebView? {
        val id = tabId?.takeIf { tabs.containsKey(it) } ?: activeTabId ?: tabOrder.firstOrNull()
        return id?.let { tabs[it] }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTabInternal(url: String): String {
        val ctx = appContext ?: return ""
        val id = "tab-" + UUID.randomUUID().toString().take(8)
        val wv = WebView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(viewportWidth, viewportHeight)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = true
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
            CookieManager.getInstance().setAcceptCookie(true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    tabMeta[id]?.let {
                        it.url = url ?: it.url
                        it.isLoading = true
                        it.canGoBack = view?.canGoBack() ?: false
                        it.canGoForward = view?.canGoForward() ?: false
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val resolvedTitle = view?.title?.takeIf { it.isNotBlank() } ?: url ?: "Untitled"
                    val resolvedUrl = url ?: tabMeta[id]?.url ?: HOME_URL
                    tabMeta[id]?.let {
                        it.title = resolvedTitle
                        it.url = resolvedUrl
                        it.isLoading = false
                        it.progress = 100
                        it.canGoBack = view?.canGoBack() ?: false
                        it.canGoForward = view?.canGoForward() ?: false
                    }
                    recordHistory(resolvedTitle, resolvedUrl)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    tabMeta[id]?.progress = newProgress
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        tabMeta[id]?.title = title
                    }
                }
            }
            setDownloadListener { dlUrl, userAgent, contentDisposition, mimeType, _ ->
                startDownload(dlUrl, userAgent, contentDisposition, mimeType)
            }
        }

        tabs[id] = wv
        tabMeta[id] = BrowserTabInfo(id = id, title = "Loading…", url = url, isLoading = true, progress = 10)
        synchronized(tabOrder) {
            tabOrder.add(id)
            activeTabId = id
        }
        hostContainer?.let { container ->
            container.addView(wv)
            updateVisibility()
        }
        wv.measure(
            View.MeasureSpec.makeMeasureSpec(viewportWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(viewportHeight, View.MeasureSpec.EXACTLY)
        )
        wv.layout(0, 0, viewportWidth, viewportHeight)
        wv.loadUrl(url)
        return id
    }

    private fun updateVisibility() {
        tabs.forEach { (id, wv) ->
            wv.visibility = if (id == activeTabId) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun syncMetaFromWebView(id: String, wv: WebView) {
        tabMeta[id]?.let {
            it.title = wv.title?.takeIf { t -> t.isNotBlank() } ?: it.title
            it.url = wv.url ?: it.url
            it.canGoBack = wv.canGoBack()
            it.canGoForward = wv.canGoForward()
        }
    }

    private fun startDownload(dlUrl: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        val ctx = appContext ?: return
        if (!dlUrl.startsWith("http://") && !dlUrl.startsWith("https://")) return
        val guessedName = guessFilename(dlUrl, contentDisposition, mimeType)
        val safeName = guessedName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val delegate = downloadDelegate
        if (delegate != null) {
            delegate(dlUrl, safeName, userAgent)
            return
        }
        val dlDir = File(AlpineInstaller.homeDir(ctx), "Downloads").apply { mkdirs() }
        val dest = File(dlDir, safeName)
        val item = DownloadItem(
            id = "dl-" + UUID.randomUUID().toString().take(6),
            filename = safeName,
            url = dlUrl,
            path = "/home/tower/Downloads/$safeName",
            sizeBytes = 0L,
            status = "Downloading",
            createdAt = System.currentTimeMillis()
        )
        synchronized(downloads) { downloads.add(0, item) }
        NotificationBus.post("Browser Download", "Downloading $safeName to /home/tower/Downloads")

        ioPool.execute {
            try {
                val conn = (URL(dlUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    if (!userAgent.isNullOrBlank()) setRequestProperty("User-Agent", userAgent)
                }
                var total = 0L
                conn.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(16384)
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            total += r
                            if (total > 50L * 1024L * 1024L) throw IllegalStateException("Download exceeded 50 MB limit")
                            out.write(buf, 0, r)
                        }
                    }
                }
                conn.disconnect()
                item.sizeBytes = total
                item.status = "Completed"
                NotificationBus.post("Download Complete", "$safeName saved to /home/tower/Downloads")
            } catch (e: Exception) {
                item.status = "Failed: ${e.message ?: "error"}"
            }
        }
    }

    private fun guessFilename(url: String, disposition: String?, mime: String?): String {
        val fromDisp = disposition?.let {
            Regex("""filename="?([^";]+)"?""").find(it)?.groupValues?.getOrNull(1)
        }
        if (!fromDisp.isNullOrBlank()) return fromDisp
        val lastSeg = url.substringBefore('?').substringAfterLast('/').takeIf { it.isNotBlank() }
        if (!lastSeg.isNullOrBlank()) return lastSeg
        val ext = when {
            mime?.contains("pdf") == true -> "pdf"
            mime?.contains("png") == true -> "png"
            mime?.contains("jpeg") == true -> "jpg"
            else -> "bin"
        }
        return "download_${System.currentTimeMillis()}.$ext"
    }

    private fun recordHistory(title: String, url: String) {
        if (url.isBlank() || url == "about:blank") return
        synchronized(history) {
            if (history.firstOrNull()?.url != url) {
                history.add(0, HistoryItem(title, url, System.currentTimeMillis()))
                if (history.size > 100) history.removeAt(history.lastIndex)
                savePersistedState()
            }
        }
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return HOME_URL
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        if (trimmed.contains('.') && !trimmed.contains(' ')) return "https://$trimmed"
        return "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(trimmed, "UTF-8")
    }

    private fun stateFile(): File? = appContext?.let { File(it.filesDir, "browser-state.json") }

    private fun loadPersistedState() {
        val file = stateFile() ?: return
        if (!file.isFile) return
        try {
            val json = JSONObject(file.readText())
            json.optJSONArray("bookmarks")?.let { arr ->
                synchronized(bookmarks) {
                    bookmarks.clear()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        bookmarks.add(BookmarkItem(o.getString("id"), o.getString("title"), o.getString("url")))
                    }
                }
            }
            json.optJSONArray("history")?.let { arr ->
                synchronized(history) {
                    history.clear()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        history.add(HistoryItem(o.getString("title"), o.getString("url"), o.optLong("visitedAt")))
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun savePersistedState() {
        val file = stateFile() ?: return
        try {
            val json = JSONObject()
            val bm = JSONArray()
            synchronized(bookmarks) {
                bookmarks.forEach { bm.put(JSONObject().put("id", it.id).put("title", it.title).put("url", it.url)) }
            }
            val hist = JSONArray()
            synchronized(history) {
                history.take(50).forEach { hist.put(JSONObject().put("title", it.title).put("url", it.url).put("visitedAt", it.visitedAt)) }
            }
            json.put("bookmarks", bm).put("history", hist)
            file.writeText(json.toString())
        } catch (_: Exception) {
        }
    }

    private fun runOnMainSync(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                block()
            } finally {
                latch.countDown()
            }
        }
        latch.await(2500, TimeUnit.MILLISECONDS)
    }
}
