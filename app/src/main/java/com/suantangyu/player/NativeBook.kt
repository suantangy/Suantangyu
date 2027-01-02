package com.suantangyu.player

// 听书（cheng 2026-12-27 拍板）：直连 tingyou.fm 的 H5 接口
// （laopaoaappi.oobyvy.vip/api/h5/listening），无签名无账号，只需
// 伪造 origin/referer + 随机 session 头。章节走现有脑队列
// （songmid=book_{albumId}_{idx}，source=book），播放地址由
// LxResolver 解析时现拉 /play（地址会过期，不囤）。书架+进度本地
// 持久化（aq_book_shelf），不进资料库/喜欢/最近。页签开关在设置
// 「底部页签」卡，照电台同规。

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.BiasAlignment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

data class BookItem(
    val id: String,
    val title: String,
    val teller: String = "",
    val author: String = "",
    val cover: String = "",
    val count: Int = 0,
    val desc: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("teller", teller)
        .put("author", author).put("cover", cover).put("count", count)

    companion object {
        fun of(o: JSONObject): BookItem? {
            val id = o.optString("id").trim()
            val title = o.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) return null
            return BookItem(
                id, title, o.optString("teller"), o.optString("author"),
                o.optString("cover_url").ifEmpty { o.optString("cover") },
                o.optInt("count"),
                o.optString("synopsis").ifEmpty { o.optString("description") }
            )
        }
    }
}

data class BookChapter(val idx: Int, val title: String)

data class ShelfEntry(
    val book: BookItem,
    var chapterIdx: Int = 1,
    var chapterTitle: String = "",
    var posMs: Long = 0L,
    var updatedAt: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject()
        .put("book", book.toJson()).put("idx", chapterIdx)
        .put("ctitle", chapterTitle).put("pos", posMs).put("at", updatedAt)
}

object NativeBookStore {
    var slotShown by mutableStateOf(false)
    var tabOn by mutableStateOf(NativeStorage.get("aq_book_tab") != "0")
    var books by mutableStateOf<List<BookItem>>(emptyList())
    var loading by mutableStateOf(false)
    var err by mutableStateOf("")
    var query by mutableStateOf("")
    // 分类：section 值（hot=热门，其余为 /filters 类型 id）
    var cats by mutableStateOf<List<Pair<String, String>>>(listOf("recent" to "最近", "fav" to "收藏", "hot" to "热门"))
    var section by mutableStateOf("hot")
    var page = 1
    var hasMore = true
    var baseBooks: List<BookItem> = emptyList()
    var baseSection = ""
    var baseHasMore = true
    var loadedOnce = false
    var shelf by mutableStateOf<List<ShelfEntry>>(loadShelf())
    var favs by mutableStateOf<List<BookItem>>(loadFavs())
    // 详情
    var detail by mutableStateOf<BookItem?>(null)
    var detailOpen by mutableStateOf(false)
    var chapters by mutableStateOf<List<BookChapter>>(emptyList())
    var detailLoading by mutableStateOf(false)
    var detailErr by mutableStateOf("")
    var reversed by mutableStateOf(false)

    private fun loadShelf(): List<ShelfEntry> = try {
        val a = JSONArray(NativeStorage.get("aq_book_shelf")?.ifEmpty { "[]" } ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val b = BookItem.of(o.optJSONObject("book") ?: return@mapNotNull null)
                ?: return@mapNotNull null
            ShelfEntry(
                b, o.optInt("idx", 1), o.optString("ctitle"),
                o.optLong("pos"), o.optLong("at")
            )
        }.sortedByDescending { it.updatedAt }
    } catch (_: Exception) { emptyList() }

    fun saveShelf() {
        val a = JSONArray(); for (e in shelf) a.put(e.toJson())
        NativeStorage.set("aq_book_shelf", a.toString())
    }

    fun shelfOf(bookId: String): ShelfEntry? = shelf.firstOrNull { it.book.id == bookId }

    /** 真出声/进度上报时记书架（服务侧调用，任意线程） */
    fun noteProgress(book: BookItem, idx: Int, ctitle: String, posMs: Long) {
        val now = System.currentTimeMillis()
        val cur = shelfOf(book.id)
        val entry = if (cur != null) {
            if (book.count > 0 || book.teller.isNotEmpty()) {
                // 补全旧书架条目的演播/集数（播放页收藏靠它）
                val merged = cur.book.copy(
                    teller = cur.book.teller.ifEmpty { book.teller },
                    cover = cur.book.cover.ifEmpty { book.cover },
                    count = if (cur.book.count > 0) cur.book.count else book.count
                )
                ShelfEntry(merged, idx, ctitle.ifEmpty { cur.chapterTitle }, posMs, now)
            } else {
            cur.chapterIdx = idx
            if (ctitle.isNotEmpty()) cur.chapterTitle = ctitle
            cur.posMs = posMs
            cur.updatedAt = now
            cur
            }
        } else ShelfEntry(book, idx, ctitle, posMs, now)
        shelf = (listOf(entry) + shelf.filterNot { it.book.id == book.id }).take(100)
        saveShelf()
    }

    fun removeFromShelf(bookId: String) {
        shelf = shelf.filterNot { it.book.id == bookId }
        saveShelf()
    }

    private fun loadFavs(): List<BookItem> = try {
        val a = JSONArray(NativeStorage.get("aq_book_favs")?.ifEmpty { "[]" } ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { BookItem.of(it) }
        }
    } catch (_: Exception) { emptyList() }

    fun isFav(bookId: String): Boolean = favs.any { it.id == bookId }

    fun toggleFav(book: BookItem) {
        // 播放页收藏手里只有书名封面：从最近/详情/列表里补演播集数
        val full = if (book.teller.isNotEmpty() && book.count > 0) book else {
            val known = shelfOf(book.id)?.book
                ?: detail?.takeIf { it.id == book.id }
                ?: books.firstOrNull { it.id == book.id }
            if (known != null) book.copy(
                teller = book.teller.ifEmpty { known.teller },
                author = book.author.ifEmpty { known.author },
                cover = book.cover.ifEmpty { known.cover },
                count = if (book.count > 0) book.count else known.count
            ) else book
        }
        favs = if (isFav(book.id)) favs.filterNot { it.id == book.id }
        else listOf(full) + favs
        val a = JSONArray(); for (b in favs) a.put(b.toJson())
        NativeStorage.set("aq_book_favs", a.toString())
    }
}

object NativeBookEngine {
    private const val BASE = "https://tingyouba.com/listening-api"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
    private val io = Executors.newSingleThreadExecutor()
    private val session = UUID.randomUUID().toString()

    /** 同步请求（解析线程/IO 线程调用），上游不稳重试 3 次 */
    fun reqSync(method: String, path: String, body: JSONObject? = null): JSONObject? {
        repeat(3) { attempt ->
            try {
                val c = URL(BASE + path).openConnection() as HttpURLConnection
                c.requestMethod = method
                c.connectTimeout = 8000; c.readTimeout = 20000
                c.setRequestProperty("User-Agent", UA)
                c.setRequestProperty("accept", "application/json")
                c.setRequestProperty("content-type", "application/json")
                c.setRequestProperty("origin", "https://tingyouba.com")
                c.setRequestProperty("referer", "https://tingyouba.com/listening")
                c.setRequestProperty("x-listening-session", session)
                c.setRequestProperty("x-listening-timezone", "Asia/Shanghai")
                if (method == "POST" && body != null) {
                    c.doOutput = true
                    c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                if (c.responseCode == 200) {
                    val text = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    if (text.isNotEmpty()) return JSONObject(text)
                }
            } catch (_: Exception) {
            }
            if (attempt < 2) try { Thread.sleep(600L * (attempt + 1)) } catch (_: Exception) {}
        }
        return null
    }

    /** LxResolver 解析 book 章节时现拉播放地址 */
    fun playUrlSync(albumId: String, idx: Int): String? {
        val d = reqSync(
            "POST", "/play",
            JSONObject().put("album_id", albumId).put("chapter_idx", idx)
        ) ?: return null
        return d.optString("play_url").ifEmpty { null }
    }

    private var loadGen = 0

    /** 启动后台预加载（cheng 2026-12-27）：主页出来后空闲拉，点进去现成 */
    fun preload() {
        val st = NativeBookStore
        if (st.tabOn && !st.loadedOnce) loadFirst()
    }

    fun loadFirst() {
        val st = NativeBookStore
        val gen = ++loadGen
        st.loading = true; st.err = ""; st.page = 1; st.hasMore = true
        val q = st.query.trim()
        val section = st.section
        if (q.isEmpty() && (section == "recent" || section == "fav")) {
            st.loading = false; st.err = ""
            if (st.cats.size <= 3) io.execute { loadCats() }
            return
        }
        // 清除搜索：留底直接恢复，不上网（cheng 2026-12-28）
        if (q.isEmpty() && st.baseSection == section && st.baseBooks.isNotEmpty()) {
            st.loading = false; st.err = ""
            st.books = st.baseBooks
            st.hasMore = st.baseHasMore
            st.page = 1
            return
        }
        io.execute {
            // 分类与书单并行拉（cheng 2026-12-27：第一次加载慢）
            if (st.cats.size <= 3) io.execute { loadCats() }
            val list = fetchPage(q, section, 1)
            post {
                if (gen != loadGen) return@post
                st.loading = false
                if (list == null) {
                    st.err = "听书连不上，稍后再试"
                } else {
                    st.books = list.first
                    st.hasMore = list.second
                    st.loadedOnce = true
                    if (q.isEmpty()) {
                        st.baseBooks = st.books
                        st.baseSection = section
                        st.baseHasMore = st.hasMore
                    }
                }
            }
        }
    }

    fun loadMore() {
        val st = NativeBookStore
        if (st.loading || !st.hasMore || st.books.isEmpty()) return
        if (st.query.isEmpty() && (st.section == "recent" || st.section == "fav")) return
        val gen = loadGen
        st.loading = true
        val q = st.query.trim()
        val section = st.section
        val next = st.page + 1
        io.execute {
            val list = fetchPage(q, section, next)
            post {
                if (gen != loadGen) return@post
                st.loading = false
                if (list != null && list.first.isNotEmpty()) {
                    st.page = next
                    val seen = st.books.map { it.id }.toSet()
                    st.books = st.books + list.first.filterNot { it.id in seen }
                    st.hasMore = list.second
                } else st.hasMore = false
            }
        }
    }

    private fun fetchPage(q: String, section: String, page: Int): Pair<List<BookItem>, Boolean>? {
        val d = when {
            q.isNotEmpty() ->
                reqSync("POST", "/search", JSONObject().put("keyword", q).put("page", page))
            section == "hot" -> reqSync("GET", "/rank?section=hot&page=$page")
            // 分类走 /category?type=（/rank 不认分类，永远回同一份列表）
            else -> reqSync("GET", "/category?type=$section&page=$page")
        } ?: return null
        val arr = d.optJSONArray("results") ?: d.optJSONArray("items")
            ?: d.optJSONArray("list") ?: d.optJSONArray("data") ?: JSONArray()
        val list = (0 until arr.length()).mapNotNull {
            arr.optJSONObject(it)?.let { o -> BookItem.of(o) }
        }
        val pages = d.optInt("pages", 0)
        val hasMore = if (pages > 0) page < pages
        else d.optBoolean("has_more", list.size >= 20)
        return list to hasMore
    }

    private fun loadCats() {
        val d = reqSync("GET", "/filters") ?: return
        val out = ArrayList<Pair<String, String>>()
        out.add("recent" to "最近")
        out.add("fav" to "收藏")
        out.add("hot" to "热门")
        val cats = d.optJSONArray("categories") ?: return
        for (i in 0 until cats.length()) {
            val types = cats.optJSONObject(i)?.optJSONArray("types") ?: continue
            for (j in 0 until types.length()) {
                val t = types.optJSONObject(j) ?: continue
                val id = t.optString("id"); val name = t.optString("name")
                if (id.isNotEmpty() && name.isNotEmpty()) out.add(id to name)
            }
        }
        if (out.size > 3) post { NativeBookStore.cats = out }
    }

    private var detailGen = 0

    fun openDetail(book: BookItem) {
        val st = NativeBookStore
        val gen = ++detailGen
        st.detail = book
        st.detailOpen = true
        NativeDockStore.detail = true
        st.chapters = emptyList()
        st.detailErr = ""
        st.reversed = false
        st.detailLoading = true
        io.execute {
            val album = reqSync("GET", "/album/${book.id}")
            val ch = reqSync("GET", "/chapters/${book.id}")
            val full = album?.let { BookItem.of(it) } ?: book
            val arr = ch?.optJSONArray("chapters")
            val list = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull {
                val o = arr.optJSONObject(it) ?: return@mapNotNull null
                BookChapter(o.optInt("index", it + 1), o.optString("title"))
            }
            post {
                if (gen != detailGen) return@post
                st.detailLoading = false
                st.detail = full
                if (list.isEmpty()) st.detailErr = "章节拉不到，稍后再试"
                else st.chapters = list
            }
        }
    }

    fun closeDetail() {
        // 只关开关，滑出动画走完由详情根清 detail 并放 Dock
        NativeBookStore.detailOpen = false
    }

    fun onDetailHidden() {
        detailGen++
        NativeBookStore.detail = null
        NativeBookStore.chapters = emptyList()
        if (!NativeDetailStore.rootShown) NativeDockStore.detail = false
    }

    private fun songJson(book: BookItem, ch: BookChapter): JSONObject = JSONObject()
        .put("songmid", "book_${book.id}_${ch.idx}")
        .put("name", book.title)
        .put("artist", "第${ch.idx}集" + if (ch.title.isNotEmpty()) " · ${ch.title}" else "")
        .put("album", book.title)
        .put("cover", book.cover)
        .put("source", "book")
        .put("book_id", book.id)
        .put("chapter_idx", ch.idx)
        .put("chapter_title", ch.title)
        .put("teller", book.teller).put("book_count", book.count)

    /**
     * 点集/续播：队列=章节窗口（点集前后共 220 集，防两千集快照
     * 超 Binder；窗口外从详情再点即重建），脑内自动下一集。
     */
    fun play(book: BookItem, chapters: List<BookChapter>, idx: Int, seekMs: Long = 0L) {
        try {
            val act = MainActivity.instance ?: return
            val pos = chapters.indexOfFirst { it.idx == idx }.coerceAtLeast(0)
            val from = (pos - 20).coerceAtLeast(0)
            val window = chapters.drop(from).take(220)
            val target = window.firstOrNull { it.idx == idx } ?: return
            val arr = JSONArray(); for (c in window) arr.put(songJson(book, c))
            val key = AqData.keyOf(songJson(book, target))
            val snap = JSONObject().put("v", 3).put("mode", "list")
                .put("curKey", key).put("queue", arr)
            act.startService(
                Intent(act, KeepAliveService::class.java)
                    .setAction(KeepAliveService.ACTION_QUEUE_SNAPSHOT)
                    .putExtra("json", snap.toString())
            )
            act.startService(
                Intent(act, KeepAliveService::class.java)
                    .setAction(KeepAliveService.ACTION_BRAIN_CMD)
                    .putExtra("cmd", if (seekMs > 2000L) "playkeyseek" else "playkey")
                    .putExtra("key", key)
                    .putExtra("seekMs", seekMs)
            )
        } catch (_: Exception) {
            try {
                Toast.makeText(MainActivity.instance, "播放失败", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
            }
        }
    }

    /** 书架续播：先拉章节再定位到存的集+秒 */
    fun resume(entry: ShelfEntry) {
        val book = entry.book
        io.execute {
            val ch = reqSync("GET", "/chapters/${book.id}")
            val arr = ch?.optJSONArray("chapters")
            val list = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull {
                val o = arr.optJSONObject(it) ?: return@mapNotNull null
                BookChapter(o.optInt("index", it + 1), o.optString("title"))
            }
            post {
                if (list.isEmpty()) {
                    try {
                        Toast.makeText(
                            MainActivity.instance, "听书连不上，稍后再试",
                            Toast.LENGTH_SHORT
                        ).show()
                    } catch (_: Exception) {
                    }
                } else play(book, list, entry.chapterIdx, entry.posMs)
            }
        }
    }

    private fun post(r: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { r() }
    }
}

private class BookPal(dark: Boolean) {
    val bg = if (dark) Color(0xFF000000) else Color(0xFFF3F3F6)
    val card = if (dark) Color(0xFF1C1C1E) else Color(0xFFFAFAFC)
    val fill = if (dark) Color(0xFF3D3D41) else Color(0xFFE8E8EB)
    val label = if (dark) Color(0xFFF5F5F7) else Color(0xFF1C1C1E)
    val label2 = if (dark) Color(0x99EBEBF5) else Color(0xB83C3C43)
    val label3 = if (dark) Color(0x73EBEBF5) else Color(0x8C3C3C43)
}

@Composable
private fun BookCover(url: String, size: androidx.compose.ui.unit.Dp, pal: BookPal) {
    val bmp = if (url.isNotEmpty()) CoverBitmap(url, tile = true) else null
    Box(
        Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(pal.fill),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(
                bmp.asImageBitmap(), null, Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else Text("📖", fontSize = 20.sp)
    }
}

@Composable
fun NativeBookRoot() {
    val st = NativeBookStore
    val dark = NativeDockStore.dark
    val pal = remember(dark) { BookPal(dark) }
    val accent = NativeDockStore.accent

    LaunchedEffect(st.slotShown) {
        if (st.slotShown && !st.loadedOnce) NativeBookEngine.loadFirst()
    }

    Box(Modifier.fillMaxSize().background(pal.bg)) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val topInset = if (NativeHomeStore.rectTopPx > 0) {
            with(density) { NativeHomeStore.rectTopPx.toDp() }
        } else 51.dp
        BookHome(pal, accent, topInset)
    }
}

@Composable
private fun BookRow(b: BookItem, pal: BookPal) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(14.dp)).background(pal.card)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { NativeBookEngine.openDetail(b) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BookCover(b.cover, 52.dp, pal)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                b.title, maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = pal.label, fontSize = 16.sp
            )
            val sub = listOf(
                b.teller,
                if (b.count > 0) "${b.count}集" else ""
            ).filter { it.isNotEmpty() }.joinToString(" · ")
            if (sub.isNotEmpty()) {
                Text(
                    sub, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = pal.label3, fontSize = 12.sp
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun BookHome(pal: BookPal, accent: Color, topInset: androidx.compose.ui.unit.Dp) {
    val st = NativeBookStore
    val listState = rememberLazyListState()
    DockCollapseWatcher(listState) { NativeDockStore.page == "book" && st.detail == null }
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= info.totalItemsCount - 5 && info.totalItemsCount > 0
        }.distinctUntilChanged().collect { near ->
            if (near) NativeBookEngine.loadMore()
        }
    }
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height(topInset))
        LazyColumn(
            Modifier.weight(1f),
            state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 150.dp)
        ) {
            item {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (NativeDockStore.dark) Color(0xFF3D3D41) else Color(0xFFE8E8EB))
                        .height(44.57.dp).padding(horizontal = 14.dp)
                ) {
                    androidx.compose.foundation.Canvas(
                        Modifier.size(16.dp).align(Alignment.CenterStart)
                    ) {
                        val k = size.width / 24f
                        drawCircle(
                            color = pal.label3, radius = 7f * k,
                            center = androidx.compose.ui.geometry.Offset(11f * k, 11f * k),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                width = 2f * k,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round
                            )
                        )
                        drawLine(
                            color = pal.label3,
                            start = androidx.compose.ui.geometry.Offset(21f * k, 21f * k),
                            end = androidx.compose.ui.geometry.Offset(16.7f * k, 16.7f * k),
                            strokeWidth = 2f * k,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round
                        )
                    }
                    if (st.query.isEmpty()) {
                        Text("搜书名", color = pal.label3, fontSize = 17.sp,
                            modifier = Modifier.align(Alignment.CenterStart).padding(start = 24.dp))
                    }
                    BasicTextField(
                        value = st.query,
                        onValueChange = {
                            val was = st.query
                            st.query = it
                            if (it.isEmpty() && was.isNotEmpty()) {
                                NativeBookEngine.loadFirst()
                            }
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = pal.label, fontSize = 17.sp),
                        cursorBrush = SolidColor(accent),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Search
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onSearch = { NativeBookEngine.loadFirst() }
                        ),
                        modifier = Modifier.fillMaxWidth().align(Alignment.CenterStart).padding(start = 24.dp, end = 28.dp)
                    )
                    if (st.query.isNotEmpty()) {
                        Box(
                            Modifier.align(Alignment.CenterEnd)
                                .size(28.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { st.query = ""; NativeBookEngine.loadFirst() },
                            contentAlignment = Alignment.Center
                        ) {
                            androidx.compose.foundation.Canvas(Modifier.size(7.dp)) {
                                val cc = pal.label3
                                val sw = 1.3.dp.toPx()
                                drawLine(cc, androidx.compose.ui.geometry.Offset(0f, 0f),
                                    androidx.compose.ui.geometry.Offset(size.width, size.height), sw,
                                    androidx.compose.ui.graphics.StrokeCap.Round)
                                drawLine(cc, androidx.compose.ui.geometry.Offset(size.width, 0f),
                                    androidx.compose.ui.geometry.Offset(0f, size.height), sw,
                                    androidx.compose.ui.graphics.StrokeCap.Round)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.padding(horizontal = 16.dp)
                        .horizontalScroll(rememberScrollState())
                ) {
                    for ((id, name) in st.cats) {
                        val on = st.section == id && st.query.isEmpty()
                        Box(
                            Modifier.clip(RoundedCornerShape(16.dp))
                                .background(if (on) accent else pal.fill)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    st.section = id; st.query = ""
                                    NativeBookEngine.loadFirst()
                                }
                                .padding(horizontal = 16.dp, vertical = 7.dp)
                        ) {
                            Text(
                                name, fontSize = 14.sp,
                                color = if (on) Color.White else pal.label2,
                                fontWeight = if (on) FontWeight(600) else FontWeight.Normal
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            when {
                st.query.isEmpty() && st.section == "recent" -> {
                    if (st.shelf.isEmpty()) item {
                        Text(
                            "还没有听过的书", color = pal.label2, fontSize = 15.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 40.dp)
                        )
                    } else {
                items(st.shelf, key = { "shelf_" + it.book.id }) { e ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(14.dp)).background(pal.card)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { NativeBookEngine.resume(e) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BookCover(e.book.cover, 44.dp, pal)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                e.book.title, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = pal.label, fontSize = 16.sp
                            )
                            Text(
                                "听到第${e.chapterIdx}集" +
                                    if (e.posMs > 2000L) " · ${e.posMs / 60000}分${(e.posMs / 1000) % 60}秒" else "",
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = accent, fontSize = 12.sp
                            )
                        }
                        Text(
                            "续播", color = accent, fontSize = 14.sp,
                            fontWeight = FontWeight(600)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                    }
                }
                st.query.isEmpty() && st.section == "fav" -> {
                    if (st.favs.isEmpty()) item {
                        Text(
                            "还没有收藏的书，点开一本书在详情页收藏",
                            color = pal.label2, fontSize = 15.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 40.dp)
                        )
                    } else {
                        items(st.favs, key = { "fav_" + it.id }) { b -> BookRow(b, pal) }
                    }
                }
                st.loading && st.books.isEmpty() -> item {
                    Box(
                        Modifier.fillMaxWidth().padding(top = 60.dp),
                        contentAlignment = Alignment.Center
                    ) { CircularProgressIndicator(color = accent) }
                }
                st.err.isNotEmpty() && st.books.isEmpty() -> item {
                    Text(
                        st.err, color = pal.label2, fontSize = 15.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 40.dp)
                    )
                }
                st.books.isEmpty() -> item {
                    Text(
                        "没找到书", color = pal.label2, fontSize = 15.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 40.dp)
                    )
                }
                else -> {
                    items(st.books, key = { it.id }) { b -> BookRow(b, pal) }
                    if (st.loading) item {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center
                        ) { CircularProgressIndicator(color = accent) }
                    }
                }
            }
        }
    }
}

@Composable
fun NativeBookDetailRoot() {
    val st = NativeBookStore
    val book = st.detail ?: return
    val pal = remember(NativeDockStore.dark) { BookPal(NativeDockStore.dark) }
    val accent = NativeDockStore.accent
    val density = androidx.compose.ui.platform.LocalDensity.current
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf(false) }
    val enterT = remember { Animatable(0f) }
    val enterA = remember { Animatable(0f) }
    val dragA = remember { Animatable(0f) }
    val ratioA = remember { Animatable(1f) }
    var dragEngaged by remember { mutableStateOf(false) }
    var gestureClosing by remember { mutableStateOf(false) }
    var rootHpx by remember { mutableStateOf(0f) }
    val shelf = st.shelfOf(book.id)
    val playingIdx = remember(NativeDockStore.trackKey) {
        val k = NativeDockStore.trackKey
        if (k.startsWith("book_${book.id}_")) {
            k.removePrefix("book_${book.id}_").substringBefore("|").toIntOrNull()
        } else null
    }
    val shownCh = if (st.reversed) st.chapters.reversed() else st.chapters
    val listState = rememberLazyListState()
    DockCollapseWatcher(listState) { NativeDockStore.page == "book" }
    LaunchedEffect(st.detailOpen) {
        if (st.detailOpen) {
            gestureClosing = false
            if (!shown) {
                shown = true
                enterT.snapTo(0f); enterA.snapTo(0f)
                dragA.snapTo(0f); ratioA.snapTo(1f)
            }
            
            
            
            
            launch { withFrameNanos { }; enterT.animateTo(1f, tween(420, easing = DetailEase)) }
            launch { withFrameNanos { }; enterA.animateTo(1f, tween(320, easing = CssEase)) }
            if (dragA.value != 0f) launch { dragA.animateTo(0f, tween(250, easing = DetailEase)) }
            if (ratioA.value != 1f) launch { ratioA.animateTo(1f, tween(200, easing = CssEase)) }
        } else if (shown) {
            if (gestureClosing) {
                shown = false; gestureClosing = false
                NativeBookEngine.onDetailHidden()
            } else {
                val target = if (rootHpx > 0f) rootHpx else 4000f
                launch { dragA.animateTo(target, tween(360, easing = DetailEase)) }
                launch { ratioA.animateTo(0f, tween(300, easing = CssEase)) }
                delay(375)
                if (!st.detailOpen) {
                    shown = false
                    NativeBookEngine.onDetailHidden()
                }
            }
        }
    }
    // 详情打开停在顶部（cheng 2026-12-27：不跳上次那集，续播走按钮）
    if (!shown) return
    BoxWithConstraints(
        Modifier.fillMaxSize().graphicsLayer { alpha = ratioA.value }
    ) {
        val viewHpx = with(density) { maxHeight.toPx() }
        rootHpx = viewHpx
        Box(
            Modifier.fillMaxSize().clipToBounds()
                .pointerInput(listState) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var downByButton = false
                        var firstEvent = true
                        var engaged = false
                        var dy = 0f
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (firstEvent) {
                                firstEvent = false
                                downByButton = ch.isConsumed
                            }
                            if (!ch.pressed) break
                            dy = ch.position.y - down.position.y
                            if (!engaged && !downByButton &&
                                dy > 12.dp.toPx() &&
                                listState.firstVisibleItemIndex == 0 &&
                                listState.firstVisibleItemScrollOffset <= 4.dp.roundToPx()
                            ) {
                                engaged = true
                                dragEngaged = true
                            }
                            if (engaged) {
                                val d = maxOf(0f, dy)
                                scope.launch {
                                    dragA.snapTo(d)
                                    ratioA.snapTo(maxOf(0.28f, 1f - d / viewHpx))
                                }
                            }
                        }
                        if (engaged) {
                            if (dragA.value > 90.dp.toPx()) {
                                gestureClosing = true
                                scope.launch {
                                    launch { dragA.animateTo(viewHpx, tween(360, easing = DetailEase)) }
                                    launch { ratioA.animateTo(0f, tween(300, easing = CssEase)) }
                                    delay(290)
                                    dragEngaged = false
                                    NativeBookEngine.closeDetail()
                                }
                            } else {
                                scope.launch {
                                    launch { dragA.animateTo(0f, tween(400, easing = DetailEase)) }
                                    launch { ratioA.animateTo(1f, tween(280, easing = CssEase)) }
                                    delay(410)
                                    dragEngaged = false
                                }
                            }
                        }
                    }
                }
        ) {
        // 第1层黑底：单独不动（只跟下拉关闭走），照音乐详情页，防淡入漏白
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { translationY = dragA.value }
                .background(Color(0xFF0C0C0E))
        )
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { translationY = dragA.value }
                .background(Color(0xFF0C0C0E))
        ) {
        // 模糊墙：照音乐详情页（封面放大模糊＋压暗）
        val wallBmp = CoverBitmap(book.cover, full = true) ?: CoverBitmap(book.cover, tile = true)
        if (wallBmp != null && android.os.Build.VERSION.SDK_INT >= 31) {
            Box(Modifier.fillMaxSize().clipToBounds()) {
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = 1.44f
                        scaleY = 1.32f
                        renderEffect = androidx.compose.ui.graphics.BlurEffect(
                            112f, 112f, TileMode.Clamp
                        )
                    }
                ) {
                    Image(
                        bitmap = wallBmp.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alignment = BiasAlignment(0f, -0.44f),
                        colorFilter = ColorFilter.colorMatrix(
                            satBrightMatrix(1.45f, 0.58f)
                        )
                    )
                }
            }
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f)))
        }
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    translationY = (1f - enterT.value) * 0.10f * viewHpx + dragA.value
                    alpha = enterA.value
                }
        ) {
        Column(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.weight(1f),
                userScrollEnabled = !dragEngaged,
                state = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 150.dp)
            ) {
                item(key = "hero") { BookHero(book, shelf, accent) }
                item(key = "chHead") {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (book.count > 0) "共${book.count}集" else "章节",
                            color = Color.White.copy(alpha = 0.45f), fontSize = 13.sp
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            if (st.reversed) "倒序" else "正序",
                            color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { st.reversed = !st.reversed }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                when {
                    st.detailLoading -> item {
                        Box(
                            Modifier.fillMaxWidth().padding(top = 40.dp),
                            contentAlignment = Alignment.Center
                        ) { CircularProgressIndicator(color = accent) }
                    }
                    st.detailErr.isNotEmpty() -> item {
                        Text(
                            st.detailErr,
                            color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 30.dp)
                        )
                    }
                    else -> items(shownCh, key = { it.idx }) { ch ->
                        val isPlaying = playingIdx == ch.idx
                        val isShelf = shelf?.chapterIdx == ch.idx
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        NativeBookEngine.play(
                                            book, st.chapters, ch.idx,
                                            if (isShelf) shelf?.posMs ?: 0L else 0L
                                        )
                                    }
                                    .padding(vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${ch.idx}",
                                    color = Color.White.copy(alpha = 0.45f),
                                    fontSize = 13.sp,
                                    modifier = Modifier.width(44.dp)
                                )
                                Text(
                                    ch.title.ifEmpty { "第${ch.idx}集" },
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = if (isPlaying) accent
                                    else Color.White.copy(alpha = 0.92f),
                                    fontSize = 15.sp,
                                    fontWeight = if (isPlaying) FontWeight(600)
                                    else FontWeight.Normal,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isPlaying) {
                                    Text("在听", color = accent, fontSize = 12.sp)
                                } else if (isShelf) {
                                    Text(
                                        "上次",
                                        color = Color.White.copy(alpha = 0.45f),
                                        fontSize = 12.sp
                                    )
                                }
                            }
                            Box(
                                Modifier.fillMaxWidth().height(1.dp)
                                    .background(Color.White.copy(alpha = 0.08f))
                            )
                        }
                    }
                }
            }
        }
    }
            // grab 横线：36×5 白 28%，随滚动上移（照音乐详情页）
            val safeTop = WindowInsets.statusBars
                .asPaddingValues().calculateTopPadding()
            val scrollOff = if (listState.firstVisibleItemIndex == 0) {
                with(density) { listState.firstVisibleItemScrollOffset.toDp() }
            } else 400.dp
            Box(
                Modifier.align(Alignment.TopCenter)
                    .offset(y = (10.dp + safeTop + 8.dp) - scrollOff)
                    .size(width = 36.dp, height = 5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color.White.copy(alpha = 0.28f))
            )
        }
    }
}

/** 听书详情 hero：照音乐详情页——整幅封面渐隐进模糊墙，书名/演播/简介居中，
 *  红心收藏＋续播胶囊同排 */
@Composable
private fun BookHero(book: BookItem, shelf: ShelfEntry?, accent: Color) {
    val st = NativeBookStore
    val heroH = 460.dp
    Box(Modifier.fillMaxWidth().height(heroH).clipToBounds()) {
        val bmp = CoverBitmap(book.cover, full = true) ?: CoverBitmap(book.cover, tile = true)
        if (bmp != null) {
            // 封面渐隐：分带 alpha 直画，参数与音乐详情页一致
            Canvas(Modifier.fillMaxSize()) {
                val iw = bmp.width.toFloat()
                val ih = bmp.height.toFloat()
                val w = size.width
                val h = size.height
                val s0 = maxOf(w / iw, h / ih)
                var dw = iw * s0
                var dh = ih * s0
                var ox = (w - dw) * 0.5f
                var oy = (h - dh) * 0.28f
                val cx = w * 0.5f
                val cy = h * 0.28f
                ox = cx + (ox - cx) * 1.02f
                oy = cy + (oy - cy) * 1.02f
                dw *= 1.02f
                dh *= 1.02f
                val img = bmp.asImageBitmap()
                val cf = ColorFilter.colorMatrix(satBrightMatrix(1.04f, 0.94f))
                fun drawSlice(top: Float, bottom: Float, a: Float) {
                    if (a <= 0.001f) return
                    clipRect(0f, top, w, bottom) {
                        drawImage(
                            image = img,
                            srcOffset = androidx.compose.ui.unit.IntOffset(0, 0),
                            srcSize = androidx.compose.ui.unit.IntSize(bmp.width, bmp.height),
                            dstOffset = androidx.compose.ui.unit.IntOffset(ox.toInt(), oy.toInt()),
                            dstSize = androidx.compose.ui.unit.IntSize(dw.toInt(), dh.toInt()),
                            alpha = a,
                            colorFilter = cf,
                            filterQuality = FilterQuality.High
                        )
                    }
                }
                drawSlice(0f, h * 0.42f, 1f)
                val stops = listOf(
                    0.42f to 1f, 0.62f to 0.78f, 0.80f to 0.35f,
                    0.92f to 0.08f, 1f to 0f
                )
                fun maskAt(f: Float): Float {
                    for (i in 0 until stops.size - 1) {
                        val (x0, a0) = stops[i]
                        val (x1, a1) = stops[i + 1]
                        if (f <= x1) return a0 + (a1 - a0) * (f - x0) / (x1 - x0)
                    }
                    return 0f
                }
                val bands = 288
                for (i in 0 until bands) {
                    val f0 = 0.42f + 0.58f * i / bands
                    val f1 = 0.42f + 0.58f * (i + 1) / bands
                    drawSlice(h * f0, h * f1, maskAt((f0 + f1) / 2f))
                }
            }
        }
        // 顶部压暗渐变＋底部标题区压暗，与音乐详情页一致
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0f to Color.Black.copy(alpha = 0.36f),
                        0.16f to Color.Black.copy(alpha = 0.08f),
                        0.36f to Color.Transparent
                    )
                )
            )
        )
        Box(
            Modifier.fillMaxWidth().height(heroH * 0.48f)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0f to Color.Transparent,
                            0.48f to Color.Black.copy(alpha = 0.28f),
                            0.78f to Color.Black.copy(alpha = 0.22f),
                            1f to Color.Transparent
                        )
                    )
                )
        )
        Column(
            Modifier.fillMaxSize()
                .padding(start = 20.dp, end = 20.dp, bottom = 22.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Bottom,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                book.title, color = Color.White, fontSize = 22.sp,
                fontWeight = FontWeight(700), maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            val sub = listOf(
                if (book.teller.isNotEmpty()) "${book.teller} 演播" else "",
                if (book.count > 0) "${book.count}集" else ""
            ).filter { it.isNotEmpty() }.joinToString(" · ")
            if (sub.isNotEmpty()) {
                Text(
                    sub, color = Color.White.copy(alpha = 0.78f), fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp).fillMaxWidth()
                )
            }
            val desc = listOf(book.author, book.desc)
                .filter { it.isNotEmpty() }.joinToString(" · ")
            if (desc.isNotEmpty()) {
                Text(
                    desc, color = Color.White.copy(alpha = 0.52f), fontSize = 12.sp,
                    lineHeight = 18.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp).fillMaxWidth(0.92f)
                )
            }
            Row(
                Modifier.padding(top = 18.dp),
                horizontalArrangement =
                    androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val fav = st.isFav(book.id)
                Box(
                    Modifier.size(40.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { st.toggleFav(book) },
                    contentAlignment = Alignment.Center
                ) {
                    DetailHeart(
                        22.dp,
                        if (fav) Color(0xFFFA2D48) else Color.White,
                        filled = fav, strokeW = 2f
                    )
                }
                Box(
                    Modifier.widthIn(min = 260.dp).height(46.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .background(accent)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (st.chapters.isNotEmpty()) {
                                if (shelf != null) NativeBookEngine.play(
                                    book, st.chapters, shelf.chapterIdx, shelf.posMs
                                ) else NativeBookEngine.play(
                                    book, st.chapters, st.chapters.first().idx, 0L
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        horizontalArrangement =
                            androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DetailPlayIcon(14.dp, Color.White)
                        Text(
                            if (shelf != null) "续播第${shelf.chapterIdx}集" else "开始收听",
                            color = Color.White, fontSize = 15.sp,
                            fontWeight = FontWeight(600)
                        )
                    }
                }
                Spacer(Modifier.width(40.dp))
            }
        }
    }
}
