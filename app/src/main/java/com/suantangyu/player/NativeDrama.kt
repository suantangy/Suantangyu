package com.suantangyu.player

import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dev.openhongguo.Episode
import dev.openhongguo.OpenhongguoClient
import dev.openhongguo.Series
import dev.openhongguo.SeriesSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// 红果短剧（cheng 2026-12-27 定）：openhongguo SDK（Apache-2.0）匿名直连，
// 界面照听书：最近/收藏/推荐＋搜索，详情照音乐详情页，播放全屏竖屏。
// 视频 CENC 加密：SDK 给密钥，播放时 DataSource 边下边解密（算法沙盒实测）。

data class DramaItem(
    val id: String, val title: String, val cover: String,
    val epCount: Int = 0, val desc: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("cover", cover)
        .put("count", epCount).put("desc", desc)

    companion object {
        fun of(s: SeriesSummary) = DramaItem(s.id, s.title, s.coverUrl, s.episodeCount, s.description)
        fun of(s: Series) = DramaItem(s.id, s.title, s.coverUrl, s.episodeCount, s.description)
        fun of(o: JSONObject) = DramaItem(
            o.optString("id"), o.optString("title"), o.optString("cover"),
            o.optInt("count"), o.optString("desc")
        )
    }
}

data class DramaRecent(val item: DramaItem, val epIdx: Int, val epId: String, val posMs: Long)

object NativeDramaStore {
    var slotShown by mutableStateOf(false)
    var tabOn by mutableStateOf(NativeStorage.get("aq_drama_tab") != "0")
    var section by mutableStateOf("hot") // recent/fav/hot
    var query by mutableStateOf("")
    var items by mutableStateOf<List<DramaItem>>(emptyList())
    var loading by mutableStateOf(false)
    var err by mutableStateOf("")
    var loadedOnce = false
    var cursor = ""
    var hasMore by mutableStateOf(false)
    var baseItems: List<DramaItem> = emptyList()
    var baseSection = ""
    var baseCursor = ""
    var baseHasMore = false

    var detail by mutableStateOf<DramaItem?>(null)
    var detailOpen by mutableStateOf(false)
    var episodes by mutableStateOf<List<Episode>>(emptyList())
    var detailLoading by mutableStateOf(false)
    var detailErr by mutableStateOf("")

    var playItem by mutableStateOf<DramaItem?>(null)
    var playEp by mutableStateOf<Episode?>(null)
    var playUrl by mutableStateOf("")
    var playKey by mutableStateOf("")
    var playLoading by mutableStateOf(false)
    var playErr by mutableStateOf("")
    var playDef by mutableStateOf("")

    var favs by mutableStateOf<List<DramaItem>>(loadFavs())
    var recent by mutableStateOf<List<DramaRecent>>(loadRecent())

    private fun loadFavs(): List<DramaItem> = try {
        val arr = JSONArray(NativeStorage.get("aq_drama_favs") ?: "[]")
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(DramaItem::of) }
    } catch (_: Exception) { emptyList() }

    private fun loadRecent(): List<DramaRecent> = try {
        val arr = JSONArray(NativeStorage.get("aq_drama_recent") ?: "[]")
        (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            DramaRecent(
                DramaItem.of(o.optJSONObject("item") ?: JSONObject()),
                o.optInt("ep", 1), o.optString("epId"), o.optLong("pos")
            )
        }
    } catch (_: Exception) { emptyList() }

    fun isFav(id: String) = favs.any { it.id == id }
    fun toggleFav(item: DramaItem) {
        favs = if (isFav(item.id)) favs.filterNot { it.id == item.id }
        else listOf(item) + favs
        NativeStorage.set(
            "aq_drama_favs",
            JSONArray(favs.map { it.toJson() }).toString()
        )
    }

    fun noteRecent(item: DramaItem, ep: Episode, posMs: Long) {
        val e = DramaRecent(item, ep.number, ep.id, posMs)
        recent = (listOf(e) + recent.filterNot { it.item.id == item.id }).take(50)
        NativeStorage.set(
            "aq_drama_recent",
            JSONArray(recent.map {
                JSONObject().put("item", it.item.toJson()).put("ep", it.epIdx)
                    .put("epId", it.epId).put("pos", it.posMs)
            }).toString()
        )
    }

    fun recentOf(id: String) = recent.firstOrNull { it.item.id == id }
}

object NativeDramaEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var client: OpenhongguoClient? = null
    private var loadGen = 0
    private var detailGen = 0
    private var playGen = 0

    private fun client(ctx: Context): OpenhongguoClient =
        client ?: synchronized(this) {
            client ?: OpenhongguoClient.create(ctx.applicationContext).also { client = it }
        }

    fun preload(ctx: Context) {
        val st = NativeDramaStore
        if (st.tabOn && !st.loadedOnce) loadFirst(ctx)
    }

    fun loadFirst(ctx: Context) {
        val st = NativeDramaStore
        val gen = ++loadGen
        val q = st.query.trim()
        val section = st.section
        if (q.isEmpty() && (section == "recent" || section == "fav")) {
            st.loading = false; st.err = ""
            return
        }
        // 清除搜索：留底直接恢复，不上网（cheng 2026-12-28）
        if (q.isEmpty() && st.baseSection == section && st.baseItems.isNotEmpty()) {
            st.loading = false; st.err = ""
            st.items = st.baseItems
            st.cursor = st.baseCursor
            st.hasMore = st.baseHasMore
            return
        }
        st.loading = true; st.err = ""
        scope.launch {
            try {
                val c = client(ctx)
                val page = when {
                    q.isNotEmpty() -> c.search(q)
                    section.contains(":") -> {
                        val (k, v) = section.split(":", limit = 2)
                        val fp = c.shortFilter(
                            dev.openhongguo.ShortFilterQuery(
                                selections = mapOf(k to listOf(v))
                            )
                        )
                        dev.openhongguo.Page(fp.items, fp.cursor, fp.hasMore)
                    }
                    else -> c.discover()
                }
                withContext(Dispatchers.Main) {
                    if (gen != loadGen) return@withContext
                    st.loading = false
                    st.items = page.items.map(DramaItem::of).distinctBy { it.id }
                    fillCovers(c, st.items)
                    st.cursor = page.cursor
                    st.hasMore = page.hasMore
                    st.loadedOnce = true
                    if (q.isEmpty()) {
                        st.baseItems = st.items
                        st.baseSection = section
                        st.baseCursor = st.cursor
                        st.baseHasMore = st.hasMore
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (gen != loadGen) return@withContext
                    st.loading = false
                    st.err = "短剧连不上，稍后再试"
                }
            }
        }
    }

    /** 搜索结果不带封面：列表先出，后台分批补，失败重试、逐个兜底 */
    private fun fillCovers(c: OpenhongguoClient, list: List<DramaItem>) {
        val missing = list.filter { it.cover.isEmpty() }
        if (missing.isEmpty()) return
        scope.launch {
            for (chunk in missing.chunked(6)) {
                var covers: Map<String, String> = emptyMap()
                for (attempt in 0 until 2) {
                    try {
                        val batch = c.getSeriesBatch(chunk.map { it.id })
                        covers = batch.mapNotNull { b ->
                            val cov = b.series?.coverUrl ?: ""
                            if (cov.isNotEmpty()) b.series!!.id to cov else null
                        }.toMap()
                        if (covers.isNotEmpty()) break
                    } catch (_: Exception) {
                    }
                }
                // 批量没补到的逐个补
                val rest = chunk.filter { covers[it.id] == null }
                if (rest.isNotEmpty()) {
                    val extra = mutableMapOf<String, String>()
                    for (it in rest) {
                        try {
                            val ser = c.getSeries(it.id)
                            if (ser.coverUrl.isNotEmpty()) extra[it.id] = ser.coverUrl
                        } catch (_: Exception) {
                        }
                    }
                    covers = covers + extra
                }
                if (covers.isEmpty()) continue
                val got = covers
                withContext(Dispatchers.Main) {
                    NativeDramaStore.items = NativeDramaStore.items.map {
                        if (it.cover.isEmpty() && got[it.id] != null) {
                            it.copy(cover = got[it.id]!!)
                        } else it
                    }
                }
            }
        }
    }

    fun loadMore(ctx: Context) {
        val st = NativeDramaStore
        if (st.loading || !st.hasMore || st.cursor.isEmpty()) return
        val gen = loadGen
        val q = st.query.trim()
        st.loading = true
        scope.launch {
            try {
                val c = client(ctx)
                val section = st.section
                val page = when {
                    q.isNotEmpty() ->
                        c.search(q, dev.openhongguo.SearchOptions(cursor = st.cursor))
                    section.contains(":") -> {
                        val (k, v) = section.split(":", limit = 2)
                        val fp = c.shortFilter(
                            dev.openhongguo.ShortFilterQuery(
                                selections = mapOf(k to listOf(v)),
                                cursor = st.cursor
                            )
                        )
                        dev.openhongguo.Page(fp.items, fp.cursor, fp.hasMore)
                    }
                    else -> c.discover(dev.openhongguo.DiscoverOptions(cursor = st.cursor))
                }
                withContext(Dispatchers.Main) {
                    if (gen != loadGen) return@withContext
                    st.loading = false
                    val seen = st.items.map { it.id }.toSet()
                    st.items = st.items + page.items.map(DramaItem::of)
                        .filterNot { it.id in seen }
                    fillCovers(c, st.items)
                    st.cursor = page.cursor
                    st.hasMore = page.hasMore
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (gen == loadGen) { st.loading = false; st.hasMore = false }
                }
            }
        }
    }

    fun openDetail(ctx: Context, item: DramaItem) {
        val st = NativeDramaStore
        val gen = ++detailGen
        st.detail = item
        st.detailOpen = true
        NativeDockStore.detail = true
        st.episodes = emptyList()
        st.detailErr = ""
        st.detailLoading = true
        scope.launch {
            try {
                val c = client(ctx)
                val eps = c.listEpisodes(item.id)
                val full = try { c.getSeries(item.id) } catch (_: Exception) { null }
                withContext(Dispatchers.Main) {
                    if (gen != detailGen) return@withContext
                    st.detailLoading = false
                    st.episodes = eps.items
                    if (full != null) st.detail = DramaItem.of(full).let { if (item.cover.isNotEmpty()) it.copy(cover = item.cover) else it }
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (gen != detailGen) return@withContext
                    st.detailLoading = false
                    st.detailErr = "分集加载失败，稍后再试"
                }
            }
        }
    }

    fun closeDetail() {
        NativeDramaStore.detailOpen = false
    }

    fun onDetailHidden() {
        detailGen++
        NativeDramaStore.detail = null
        NativeDramaStore.episodes = emptyList()
        if (!NativeDetailStore.rootShown && !NativeBookStore.detailOpen) {
            NativeDockStore.detail = false
        }
    }

    fun play(ctx: Context, item: DramaItem, ep: Episode) {
        val st = NativeDramaStore
        val gen = ++playGen
        st.playItem = item
        st.playEp = ep
        st.playUrl = ""
        st.playKey = ""
        st.playErr = ""
        st.playLoading = true
        // 看剧先把音乐暂停
        try {
            val act = MainActivity.instance
            act?.startService(
                Intent(act, KeepAliveService::class.java)
                    .setAction(KeepAliveService.ACTION_BRAIN_CMD)
                    .putExtra("cmd", "pause")
            )
        } catch (_: Exception) {
        }
        scope.launch {
            try {
                val c = client(ctx)
                val r = c.resolvePlayback(ep.id)
                val streams = r.playback.streams.filter { it.url.isNotEmpty() }
                // cheng 2026-12-29 定：默认最高分辨率，不调节
                val pick = streams.maxByOrNull { it.height }
                    ?: throw IllegalStateException("no stream")
                withContext(Dispatchers.Main) {
                    if (gen != playGen) return@withContext
                    st.playLoading = false
                    st.playKey = r.contentKey?.key ?: ""
                    st.playDef = pick.definition
                    st.playUrl = pick.url
                    st.noteRecent(item, ep, 0L)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (gen != playGen) return@withContext
                    st.playLoading = false
                    st.playErr = "这一集播不了，换一集试试"
                }
            }
        }
    }

    suspend fun danmaku(ctx: Context, seriesId: String, epId: String): List<dev.openhongguo.Danmaku> {
        val c = client(ctx)
        val out = ArrayList<dev.openhongguo.Danmaku>()
        var cursor: String? = null
        repeat(20) {
            val page = c.listDanmaku(
                seriesId, epId,
                dev.openhongguo.DanmakuOptions(cursor, null, 500)
            )
            out.addAll(page.items)
            if (!page.hasMore || page.cursor.isNullOrEmpty()) return out
            cursor = page.cursor
        }
        return out
    }

    fun closePlay() {
        playGen++
        val st = NativeDramaStore
        st.playItem = null
        st.playEp = null
        st.playUrl = ""
        st.playKey = ""
        st.playErr = ""
        st.playLoading = false
    }
}

// ——— CENC 边下边解密 ———
// moov 在文件头：先拉头部解析 senc 样本表，播放读取时按样本范围 AES-CTR 解密，
// moov 里 encv/enca 改回 hvc1/mp4a、sinf/senc 改 free（等长改名），播放器当普通 mp4 播。

private class CencSample(
    val offset: Long, val size: Int, val iv: ByteArray,
    val subs: List<Pair<Int, Int>> // clear, encrypted
)

private class CencMap(val samples: List<CencSample>, val patches: List<Pair<Long, ByteArray>>)

private fun parseCenc(head: ByteArray): CencMap? {
    fun u32(off: Int): Long =
        ((head[off].toInt() and 0xFF).toLong() shl 24) or
            ((head[off + 1].toInt() and 0xFF).toLong() shl 16) or
            ((head[off + 2].toInt() and 0xFF).toLong() shl 8) or
            (head[off + 3].toInt() and 0xFF).toLong()
    fun type(off: Int) = String(head, off + 4, 4, Charsets.US_ASCII)
    fun boxes(start: Int, end: Int): List<Triple<Int, Int, String>> {
        val out = ArrayList<Triple<Int, Int, String>>()
        var i = start
        while (i + 8 <= end && i + 8 <= head.size) {
            var size = u32(i)
            if (size == 1L) {
                if (i + 16 > head.size) break
                size = (u32(i + 8) shl 32) or u32(i + 12)
            }
            if (size == 0L) size = (end - i).toLong()
            if (size < 8) break
            out.add(Triple(i, (i + size).toInt(), type(i)))
            i += size.toInt()
        }
        return out
    }
    fun find(start: Int, end: Int, path: List<String>): List<Pair<Int, Int>> {
        var cur = listOf(start to end)
        for ((depth, name) in path.withIndex()) {
            val nxt = ArrayList<Pair<Int, Int>>()
            for ((s, e) in cur) {
                val from = if (depth == 0) s else s + 8
                for ((bs, be, bt) in boxes(from, e)) {
                    if (bt == name) nxt.add(bs to be)
                }
            }
            cur = nxt
        }
        return cur
    }
    val moov = find(0, head.size, listOf("moov")).firstOrNull() ?: return null
    if (moov.second > head.size) return null // moov 没拉全
    val samples = ArrayList<CencSample>()
    for ((ts, te) in find(moov.first + 8, moov.second, listOf("trak"))) {
        val stbl = find(ts + 8, te, listOf("mdia", "minf", "stbl")).firstOrNull() ?: continue
        val (s, e) = stbl
        var sizes = emptyList<Int>()
        for ((bs, _) in find(s + 8, e, listOf("stsz"))) {
            val sampleSize = u32(bs + 12).toInt()
            val count = u32(bs + 16).toInt()
            sizes = if (sampleSize > 0) List(count) { sampleSize }
            else (0 until count).map { u32(bs + 20 + 4 * it).toInt() }
        }
        val stsc = ArrayList<Triple<Int, Int, Int>>()
        for ((bs, _) in find(s + 8, e, listOf("stsc"))) {
            val count = u32(bs + 12).toInt()
            for (k in 0 until count) {
                stsc.add(
                    Triple(
                        u32(bs + 16 + 12 * k).toInt(),
                        u32(bs + 20 + 12 * k).toInt(),
                        u32(bs + 24 + 12 * k).toInt()
                    )
                )
            }
        }
        var chunks = emptyList<Long>()
        for ((bs, _) in find(s + 8, e, listOf("stco"))) {
            val count = u32(bs + 12).toInt()
            chunks = (0 until count).map { u32(bs + 16 + 4 * it) }
        }
        for ((bs, _) in find(s + 8, e, listOf("co64"))) {
            val count = u32(bs + 12).toInt()
            chunks = (0 until count).map {
                (u32(bs + 16 + 8 * it) shl 32) or u32(bs + 20 + 8 * it)
            }
        }
        val senc = ArrayList<Pair<ByteArray, List<Pair<Int, Int>>>>()
        for ((bs, _) in find(s + 8, e, listOf("senc"))) {
            val flags = (u32(bs + 8) and 0xFFFFFF).toInt()
            val count = u32(bs + 12).toInt()
            var p = bs + 16
            for (k in 0 until count) {
                val iv = head.copyOfRange(p, p + 8); p += 8
                val subs = ArrayList<Pair<Int, Int>>()
                if (flags and 2 != 0) {
                    val n = ((head[p].toInt() and 0xFF) shl 8) or (head[p + 1].toInt() and 0xFF)
                    p += 2
                    for (j in 0 until n) {
                        val clear = ((head[p].toInt() and 0xFF) shl 8) or
                            (head[p + 1].toInt() and 0xFF)
                        val enc = u32(p + 2).toInt()
                        p += 6
                        subs.add(clear to enc)
                    }
                }
                senc.add(iv to subs)
            }
        }
        var idx = 0
        for ((ci, coff) in chunks.withIndex()) {
            var per = 1
            for ((first, spc, _) in stsc) if (ci + 1 >= first) per = spc
            var off = coff
            for (j in 0 until per) {
                if (idx >= sizes.size) break
                val (iv, subs) = senc.getOrNull(idx) ?: (ByteArray(8) to emptyList())
                samples.add(CencSample(off, sizes[idx], iv, subs))
                off += sizes[idx]
                idx++
            }
        }
    }
    if (samples.isEmpty()) return null
    samples.sortBy { it.offset }
    val patches = ArrayList<Pair<Long, ByteArray>>()
    val renames = listOf(
        "encv" to "hvc1", "enca" to "mp4a", "sinf" to "free", "senc" to "free"
    )
    val moovText = String(head, moov.first, moov.second - moov.first, Charsets.ISO_8859_1)
    for ((old, new) in renames) {
        var i = moovText.indexOf(old)
        while (i >= 0) {
            patches.add((moov.first + i).toLong() to new.toByteArray(Charsets.US_ASCII))
            i = moovText.indexOf(old, i + 4)
        }
    }
    return CencMap(samples, patches)
}

private class DramaDataSource(
    private val url: String,
    private val keyHex: String
) : DataSource {
    private val delegate = DefaultHttpDataSource.Factory()
        .setUserAgent("Mozilla/5.0")
        .setAllowCrossProtocolRedirects(true)
        .createDataSource()
    @Volatile private var map: CencMap? = null
    private var pos = 0L
    private val key: ByteArray = if (keyHex.length == 32) {
        ByteArray(16) { keyHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    } else ByteArray(0)

    override fun addTransferListener(transferListener: TransferListener) {
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        if (key.isNotEmpty() && map == null) {
            map = try { fetchMap() } catch (_: Exception) { null }
        }
        pos = dataSpec.position
        return delegate.open(dataSpec)
    }

    private fun fetchMap(): CencMap? {
        var size = 512 * 1024
        repeat(3) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 15000
            c.setRequestProperty("Range", "bytes=0-${size - 1}")
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            val head = c.inputStream.use { it.readBytes() }
            parseCenc(head)?.let { return it }
            size *= 3
        }
        return null
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = delegate.read(buffer, offset, length)
        if (n <= 0) return n
        val m = map
        if (m != null && key.isNotEmpty()) transform(m, buffer, offset, n, pos)
        pos += n
        return n
    }

    private fun transform(m: CencMap, buf: ByteArray, off: Int, len: Int, start: Long) {
        val end = start + len
        for ((p, bytes) in m.patches) {
            for (i in bytes.indices) {
                val at = p + i
                if (at in start until end) buf[off + (at - start).toInt()] = bytes[i]
            }
        }
        // 二分找第一个可能重叠的样本
        var lo = 0
        var hi = m.samples.size - 1
        var first = m.samples.size
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val s = m.samples[mid]
            if (s.offset + s.size > start) {
                first = mid; hi = mid - 1
            } else lo = mid + 1
        }
        for (si in first until m.samples.size) {
            val s = m.samples[si]
            if (s.offset >= end) break
            val subs = if (s.subs.isEmpty()) listOf(0 to s.size) else s.subs
            var p = s.offset
            var ctrOff = 0L
            for ((clear, enc) in subs) {
                p += clear
                if (enc > 0) {
                    decryptRange(buf, off, start, end, p, p + enc, s.iv, ctrOff)
                    ctrOff += enc
                }
                p += enc
            }
        }
    }

    private fun decryptRange(
        buf: ByteArray, off: Int, bufStart: Long, bufEnd: Long,
        rangeStart: Long, rangeEnd: Long, iv: ByteArray, ctrBase: Long
    ) {
        val from = maxOf(rangeStart, bufStart)
        val to = minOf(rangeEnd, bufEnd)
        if (from >= to) return
        val encOff = ctrBase + (from - rangeStart)
        val iv16 = ByteArray(16)
        iv.copyInto(iv16, 0, 0, minOf(8, iv.size))
        var counter = java.math.BigInteger(1, iv16)
            .add(java.math.BigInteger.valueOf(encOff / 16))
        val ctrBytes = counter.toByteArray()
        val ctr16 = ByteArray(16)
        val srcPos = maxOf(0, ctrBytes.size - 16)
        val dstPos = maxOf(0, 16 - ctrBytes.size)
        ctrBytes.copyInto(ctr16, dstPos, srcPos, ctrBytes.size)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ctr16)
        )
        val skip = (encOff % 16).toInt()
        if (skip > 0) cipher.update(ByteArray(skip))
        val at = off + (from - bufStart).toInt()
        val n = (to - from).toInt()
        val out = cipher.update(buf, at, n)
        out.copyInto(buf, at)
    }

    override fun getUri(): Uri? = delegate.uri
    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders
    override fun close() = delegate.close()
}

private class DramaPal(dark: Boolean) {
    val bg = if (dark) Color(0xFF000000) else Color(0xFFF3F3F6)
    val card = if (dark) Color(0xFF1C1C1E) else Color(0xFFFAFAFC)
    val fill = if (dark) Color(0xFF3D3D41) else Color(0xFFE8E8EB)
    val label = if (dark) Color(0xFFF5F5F7) else Color(0xFF1C1C1E)
    val label2 = if (dark) Color(0x99EBEBF5) else Color(0xB83C3C43)
    val label3 = if (dark) Color(0x73EBEBF5) else Color(0x8C3C3C43)
}

@Composable
private fun DramaCover(url: String, pal: DramaPal, modifier: Modifier) {
    val bmp = if (url.isNotEmpty()) CoverBitmap(url, tile = true) else null
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(pal.fill)) {
        if (bmp != null) {
            Image(
                bmp.asImageBitmap(), null, Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
    }
}

@Composable
fun NativeDramaRoot() {
    val st = NativeDramaStore
    val ctx = LocalContext.current
    val pal = remember(NativeDockStore.dark) { DramaPal(NativeDockStore.dark) }
    val accent = NativeDockStore.accent
    LaunchedEffect(st.slotShown) {
        if (st.slotShown && !st.loadedOnce) NativeDramaEngine.loadFirst(ctx)
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val topInset = if (NativeHomeStore.rectTopPx > 0) {
        with(density) { NativeHomeStore.rectTopPx.toDp() }
    } else 51.dp
    val shown: List<DramaItem> = when {
        st.query.isNotEmpty() -> st.items
        st.section == "recent" -> st.recent.map { it.item }
        st.section == "fav" -> st.favs
        else -> st.items
    }
    // 搜索框和分类跟内容一起滚（照听书，cheng 2026-12-28）；
    // 内容区在标题行下面，顶栏不透明（照其它页面）
    Column(Modifier.fillMaxSize().background(pal.bg)) {
    Spacer(Modifier.height(topInset))
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.weight(1f),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 16.dp, end = 16.dp, bottom = 150.dp
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "head", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(3) }) {
            Column {
                Box(
                    Modifier.fillMaxWidth()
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
                    if (st.query.isEmpty()) Text("搜短剧", color = pal.label3, fontSize = 17.sp,
                            modifier = Modifier.align(Alignment.CenterStart).padding(start = 24.dp))
                    BasicTextField(
                        value = st.query,
                        onValueChange = {
                            val was = st.query
                            st.query = it
                            if (it.isEmpty() && was.isNotEmpty()) {
                                NativeDramaEngine.loadFirst(ctx)
                            }
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = pal.label, fontSize = 17.sp),
                        cursorBrush = SolidColor(accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { NativeDramaEngine.loadFirst(ctx) }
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
                                ) { st.query = ""; NativeDramaEngine.loadFirst(ctx) },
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
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    val cats = listOf(
                        "recent" to "最近", "fav" to "收藏", "hot" to "推荐",
                        "genre:short_play" to "真人剧",
                        "genre:comic_series" to "漫剧",
                        "genre:ai_series" to "AI剧",
                        "category_dim_theme:cate_5000" to "爱情",
                        "category_dim_theme:cate_5007" to "古装",
                        "category_dim_theme:cate_5008" to "玄幻",
                        "category_dim_theme:cate_5022" to "都市",
                        "category_dim_theme:cate_5004" to "悬疑",
                        "category_dim_theme:cate_5024" to "喜剧",
                        "category_dim_theme:cate_5025" to "科幻",
                        "category_dim_theme:cate_5001" to "家庭",
                        "category_dim_theme:cate_5031" to "反转",
                        "category_dim_theme:cate_9165" to "动作",
                        "category_dim_theme:cate_5006" to "志怪",
                        "category_dim_theme:cate_5021" to "年代",
                        "category_dim_theme:cate_5023" to "青春",
                        "category_dim_theme:cate_5132" to "惊悚"
                    )
                    for ((id, name) in cats) {
                        val on = st.section == id && st.query.isEmpty()
                        Box(
                            Modifier.clip(RoundedCornerShape(16.dp))
                                .background(if (on) accent else pal.fill)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    st.section = id; st.query = ""
                                    NativeDramaEngine.loadFirst(ctx)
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
            }
        }
        when {
            st.loading && shown.isEmpty() -> item(
                key = "load",
                span = { androidx.compose.foundation.lazy.grid.GridItemSpan(3) }
            ) {
                Box(
                    Modifier.fillMaxWidth().padding(top = 60.dp),
                    contentAlignment = Alignment.Center
                ) { CircularProgressIndicator(color = accent) }
            }
            st.err.isNotEmpty() && shown.isEmpty() -> item(
                key = "err",
                span = { androidx.compose.foundation.lazy.grid.GridItemSpan(3) }
            ) {
                Box(
                    Modifier.fillMaxWidth().padding(top = 60.dp),
                    contentAlignment = Alignment.Center
                ) { Text(st.err, color = pal.label2, fontSize = 15.sp) }
            }
            shown.isEmpty() -> item(
                key = "empty",
                span = { androidx.compose.foundation.lazy.grid.GridItemSpan(3) }
            ) {
                Box(
                    Modifier.fillMaxWidth().padding(top = 60.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        when (st.section) {
                            "recent" -> "还没有看过的剧"
                            "fav" -> "还没有收藏的剧，点开一部在详情页收藏"
                            else -> "暂无短剧"
                        },
                        color = pal.label2, fontSize = 15.sp
                    )
                }
            }
            else -> {
                items(shown, key = { it.id }) { item ->
                    Column(
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { NativeDramaEngine.openDetail(ctx, item) }
                    ) {
                        DramaCover(
                            item.cover, pal,
                            Modifier.fillMaxWidth().aspectRatio(0.72f)
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            item.title, color = pal.label, fontSize = 14.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            lineHeight = 18.sp
                        )
                        val rec = st.recentOf(item.id)
                        Text(
                            when {
                                st.section == "recent" && rec != null -> "看到第${rec.epIdx}集"
                                item.epCount > 0 -> "全${item.epCount}集"
                                else -> ""
                            },
                            color = pal.label3, fontSize = 12.sp
                        )
                    }
                }
                if (st.hasMore && st.section != "recent" && st.section != "fav") {
                    item(
                        key = "more",
                        span = { androidx.compose.foundation.lazy.grid.GridItemSpan(3) }
                    ) {
                        LaunchedEffect(shown.size) { NativeDramaEngine.loadMore(ctx) }
                        if (st.loading) {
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
    }
}

/** 短剧详情：照听书详情——全屏盖标题行、封面渐隐模糊墙、选集网格 */
@Composable
fun NativeDramaDetailRoot() {
    val st = NativeDramaStore
    val item = st.detail ?: return
    val ctx = LocalContext.current
    val accent = NativeDockStore.accent
    var shown by remember { mutableStateOf(false) }
    var gestureClosing by remember { mutableStateOf(false) }
    val ratioA = remember { androidx.compose.animation.core.Animatable(1f) }
    val rec = st.recentOf(item.id)
    // 下拉关闭照音乐/听书详情：列表在顶下拉接管，过 90dp 松手关
    val dragA = remember { androidx.compose.animation.core.Animatable(0f) }
    val enterA = remember { androidx.compose.animation.core.Animatable(0f) }
    val enterT = remember { androidx.compose.animation.core.Animatable(0f) }
    val screenHpx = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp.toPx()
    }
    LaunchedEffect(st.detailOpen) {
        if (st.detailOpen) {
            gestureClosing = false
            if (!shown) {
                shown = true
                enterT.snapTo(0f); enterA.snapTo(0f)
                dragA.snapTo(0f); ratioA.snapTo(1f)
            }
            launch { androidx.compose.runtime.withFrameNanos { }; enterT.animateTo(1f, androidx.compose.animation.core.tween(420, easing = DetailEase)) }
            launch { androidx.compose.runtime.withFrameNanos { }; enterA.animateTo(1f, androidx.compose.animation.core.tween(320, easing = CssEase)) }
        } else if (shown) {
            if (gestureClosing) {
                shown = false; gestureClosing = false
                NativeDramaEngine.onDetailHidden()
            } else {
                launch { dragA.animateTo(screenHpx, androidx.compose.animation.core.tween(360, easing = DetailEase)) }
                launch { ratioA.animateTo(0f, androidx.compose.animation.core.tween(300, easing = CssEase)) }
                kotlinx.coroutines.delay(375)
                if (!st.detailOpen) {
                    shown = false
                    NativeDramaEngine.onDetailHidden()
                }
            }
        }
    }
    if (!shown) return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val listState = rememberLazyListState()
    val density2 = androidx.compose.ui.platform.LocalDensity.current
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer { alpha = ratioA.value }
            .pointerInput(listState) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var engaged = false
                    var dy = 0f
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        dy = ch.position.y - down.position.y
                        if (!engaged && dy > 12.dp.toPx() &&
                            listState.firstVisibleItemIndex == 0 &&
                            listState.firstVisibleItemScrollOffset <= 4.dp.roundToPx()
                        ) {
                            engaged = true
                        }
                        if (engaged) {
                            val d = maxOf(0f, dy)
                            scope.launch { dragA.snapTo(d); ratioA.snapTo(maxOf(0.28f, 1f - d / screenHpx)) }
                        }
                    }
                    if (engaged) {
                        if (dragA.value > 90.dp.toPx()) {
                            scope.launch {
                                gestureClosing = true
                                launch { ratioA.animateTo(0f, androidx.compose.animation.core.tween(300, easing = CssEase)) }
                                dragA.animateTo(
                                    screenHpx,
                                    androidx.compose.animation.core.tween(360, easing = DetailEase)
                                )
                                NativeDramaEngine.closeDetail()
                            }
                        } else {
                            scope.launch {
                                launch { ratioA.animateTo(1f, androidx.compose.animation.core.tween(280, easing = CssEase)) }
                                dragA.animateTo(
                                    0f,
                                    androidx.compose.animation.core.tween(350)
                                )
                            }
                        }
                    }
                }
            }
    ) {
    // 第1层黑底：单独不动（只跟下拉关闭走），照音乐详情页，防淡入漏白
    Box(
        Modifier.fillMaxSize()
            .offset { androidx.compose.ui.unit.IntOffset(0, dragA.value.toInt()) }
            .graphicsLayer {
                alpha = maxOf(0.28f, 1f - dragA.value / 2400f)
            }
            .background(Color(0xFF0C0C0E))
    )
    Box(
        Modifier.fillMaxSize()
            .offset { androidx.compose.ui.unit.IntOffset(0, dragA.value.toInt()) }
            .background(Color(0xFF0C0C0E))
    ) {
        val wallBmp = CoverBitmap(item.cover, full = true) ?: CoverBitmap(item.cover, tile = true)
        if (wallBmp != null && android.os.Build.VERSION.SDK_INT >= 31) {
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp))) {
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = 1.44f; scaleY = 1.32f
                        renderEffect = androidx.compose.ui.graphics.BlurEffect(
                            112f, 112f, androidx.compose.ui.graphics.TileMode.Clamp
                        )
                    }
                ) {
                    Image(
                        bitmap = wallBmp.asImageBitmap(), contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alignment = androidx.compose.ui.BiasAlignment(0f, -0.44f),
                        colorFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(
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
            .offset { androidx.compose.ui.unit.IntOffset(0, ((1f - enterT.value) * 0.10f * screenHpx + dragA.value).toInt()) }
            .graphicsLayer { alpha = enterA.value }
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 150.dp)
        ) {
            item(key = "head") {
                DramaHero(item, rec, accent)
            }
            item(key = "epHead") {
                Text(
                    "选集", color = Color.White, fontSize = 16.sp,
                    fontWeight = FontWeight(600),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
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
                        st.detailErr, color = Color.White.copy(alpha = 0.7f),
                        fontSize = 15.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 30.dp)
                    )
                }
                else -> {
                    val eps = st.episodes
                    val rows = eps.chunked(5)
                    items(rows, key = { it.first().id }) { row ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            for (ep in row) {
                                val isRec = rec?.epIdx == ep.number
                                Box(
                                    Modifier.weight(1f).height(44.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isRec) accent
                                            else Color.White.copy(alpha = 0.12f)
                                        )
                                        .clickable(
                                            interactionSource = remember {
                                                MutableInteractionSource()
                                            },
                                            indication = null
                                        ) { NativeDramaEngine.play(ctx, item, ep) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "${ep.number}",
                                        color = Color.White, fontSize = 14.sp,
                                        fontWeight = if (isRec) FontWeight(600)
                                        else FontWeight.Normal
                                    )
                                }
                            }
                            repeat(5 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }
        }
        // grab 横线
        Box(
            Modifier.align(Alignment.TopCenter)
                .padding(top = 54.dp)
                .size(width = 36.dp, height = 5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Color.White.copy(alpha = 0.28f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { NativeDramaEngine.closeDetail() }
        )
    }
    }
}


/** 短剧详情头：照听书/音乐详情——整幅封面渐隐进模糊墙 */
@Composable
private fun DramaHero(item: DramaItem, rec: DramaRecent?, accent: Color) {
    val st = NativeDramaStore
    val ctx = LocalContext.current
    val heroH = 460.dp
    Box(Modifier.fillMaxWidth().height(heroH).clipToBounds()) {
        val bmp = CoverBitmap(item.cover, full = true) ?: CoverBitmap(item.cover, tile = true)
        if (bmp != null) {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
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
                val cf = androidx.compose.ui.graphics.ColorFilter.colorMatrix(
                    satBrightMatrix(1.04f, 0.94f)
                )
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
                            filterQuality = androidx.compose.ui.graphics.FilterQuality.High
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
        Box(
            Modifier.fillMaxSize().background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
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
                    androidx.compose.ui.graphics.Brush.verticalGradient(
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
            verticalArrangement = Arrangement.Bottom,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                item.title, color = Color.White, fontSize = 22.sp,
                fontWeight = FontWeight(700), maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            if (item.epCount > 0) {
                Text(
                    "全${item.epCount}集",
                    color = Color.White.copy(alpha = 0.78f), fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            if (item.desc.isNotEmpty()) {
                Text(
                    item.desc, color = Color.White.copy(alpha = 0.52f),
                    fontSize = 12.sp, lineHeight = 18.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp).fillMaxWidth(0.92f)
                )
            }
            Row(
                Modifier.padding(top = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val fav = st.isFav(item.id)
                Box(
                    Modifier.size(40.dp).clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { st.toggleFav(item) },
                    contentAlignment = Alignment.Center
                ) {
                    DetailHeart(
                        22.dp,
                        if (fav) Color(0xFFFA2D48) else Color.White,
                        filled = fav, strokeW = 2f
                    )
                }
                Box(
                    Modifier.width(260.dp).height(46.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .background(accent)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            val eps = st.episodes
                            if (eps.isNotEmpty()) {
                                val target = eps.firstOrNull {
                                    it.number == (rec?.epIdx ?: 1)
                                } ?: eps.first()
                                NativeDramaEngine.play(ctx, item, target)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DetailPlayIcon(14.dp, Color.White)
                        Text(
                            if (rec != null) "续看第${rec.epIdx}集" else "开始观看",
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

/** 短剧播放：全屏竖屏，点按暂停/继续，播完自动下一集 */
@Composable
fun NativeDramaPlayRoot() {
    val st = NativeDramaStore
    val item = st.playItem ?: return
    val ep = st.playEp ?: return
    val ctx = LocalContext.current
    val accent = NativeDockStore.accent
    var playing by remember { mutableStateOf(true) }
    var videoAspect by remember { mutableStateOf(9f / 16f) }
    var posMs by remember(ep.id) { mutableStateOf(0L) }
    var dmPos by remember(ep.id) { mutableStateOf(0L) }
    var durMs by remember(ep.id) { mutableStateOf(0L) }
    var seeking by remember(ep.id) { mutableStateOf(false) }
    var seekPos by remember(ep.id) { mutableStateOf(0L) }
    var danmakuOn by remember { mutableStateOf(false) }
    var danmakus by remember(ep.id) { mutableStateOf<List<dev.openhongguo.Danmaku>>(emptyList()) }
    var epSheet by remember { mutableStateOf(false) }
    var landscape by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var showCtl by remember { mutableStateOf(false) }
    var lastTapMs by remember { mutableStateOf(0L) }
    var lockShow by remember { mutableStateOf(true) }
    var lockShowAt by remember { mutableStateOf(0L) }
    // 上锁后 3 秒锁自动隐藏（cheng 2026-12-31 定）
    androidx.compose.runtime.LaunchedEffect(locked, lockShowAt) {
        if (locked) {
            lockShow = true
            kotlinx.coroutines.delay(3000)
            lockShow = false
        } else lockShow = true
    }
    val isLand = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    // 短剧播放保持亮屏，退出恢复（cheng 2027-01-01）
    androidx.compose.runtime.DisposableEffect(Unit) {
        val act = ctx as? android.app.Activity
        act?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            act?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    // 横屏藏状态栏（cheng 2026-12-30 定），退出横屏/播放恢复
    androidx.compose.runtime.LaunchedEffect(isLand) {
        try {
            val act = ctx as? android.app.Activity
            val ctrl = act?.window?.let {
                androidx.core.view.WindowCompat.getInsetsController(it, it.decorView)
            }
            if (isLand) {
                ctrl?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            } else ctrl?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } catch (_: Exception) {
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            try {
                val act = ctx as? android.app.Activity
                act?.window?.let {
                    androidx.core.view.WindowCompat.getInsetsController(it, it.decorView)
                        .show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                }
            } catch (_: Exception) {
            }
        }
    }
    val player = remember {
        ExoPlayer.Builder(ctx).build()
    }
    DisposableEffect(Unit) {
        onDispose { player.release() }
    }
    LaunchedEffect(st.playUrl, st.playKey) {
        if (st.playUrl.isEmpty()) return@LaunchedEffect
        val source = ProgressiveMediaSource.Factory(
            DataSource.Factory { DramaDataSource(st.playUrl, st.playKey) }
        ).createMediaSource(MediaItem.fromUri(st.playUrl))
        player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = true
        playing = true
    }
    DisposableEffect(player, ep.id) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.height > 0) {
                    videoAspect = videoSize.width.toFloat() / videoSize.height
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    val eps = NativeDramaStore.episodes
                    val next = eps.firstOrNull { it.number == ep.number + 1 }
                    if (next != null) NativeDramaEngine.play(ctx, item, next)
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    // 照音乐播放页：200ms 直接读真实位置与总时长，不匀速推不校准不钉时长（cheng 2026-12-31）
    LaunchedEffect(ep.id) {
        var lastNote = 0L
        while (true) {
            if (!seeking) posMs = player.currentPosition.coerceAtLeast(0L)
            if (player.duration > 0) durMs = player.duration
            if (posMs > 0 && posMs - lastNote > 1000) {
                lastNote = posMs
                st.noteRecent(item, ep, posMs)
            }
            kotlinx.coroutines.delay(200)
        }
    }
    LaunchedEffect(danmakuOn, ep.id) {
        if (!danmakuOn) return@LaunchedEffect
        while (true) {
            androidx.compose.runtime.withFrameMillis { }
            dmPos = player.currentPosition.coerceAtLeast(0L)
        }
    }
    LaunchedEffect(danmakuOn, ep.id) {
        if (danmakuOn && danmakus.isEmpty()) {
            try {
                danmakus = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    NativeDramaEngine.danmaku(ctx, item.id, ep.id)
                }
            } catch (_: Exception) {
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            try {
                (ctx as? android.app.Activity)?.requestedOrientation =
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } catch (_: Exception) {
            }
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val vw = if (isLand) maxHeight * videoAspect else maxWidth
            val vh = if (isLand) maxHeight else maxWidth / videoAspect
            AndroidView(
            factory = { c ->
                TextureView(c).also { tv ->
                    tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(
                            surface: SurfaceTexture, w: Int, h: Int
                        ) { player.setVideoTextureView(tv) }
                        override fun onSurfaceTextureSizeChanged(
                            surface: SurfaceTexture, w: Int, h: Int
                        ) {}
                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            player.clearVideoTextureView(tv)
                            return true
                        }
                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
                    }
                }
            },
            modifier = Modifier.align(Alignment.Center)
                .offset(x = if (isLand) (-19).dp else 0.dp)
                .width(vw).height(vh)
            )
        }
        // 点按暂停/继续，上滑下一集、下滑上一集（cheng 2026-12-28）
        Box(
            Modifier.fillMaxSize().pointerInput(ep.id, locked, isLand) {
                awaitEachGesture {
                    if (locked) {
                        awaitFirstDown(requireUnconsumed = false)
                        lockShowAt = System.currentTimeMillis()
                        return@awaitEachGesture
                    }
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var dy = 0f
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        dy = ch.position.y - down.position.y
                    }
                    val eps = NativeDramaStore.episodes
                    when {
                        dy < -120f -> eps.firstOrNull { it.number == ep.number + 1 }
                            ?.let { NativeDramaEngine.play(ctx, item, it) }
                        dy > 120f -> eps.firstOrNull { it.number == ep.number - 1 }
                            ?.let { NativeDramaEngine.play(ctx, item, it) }
                        else -> if (!isLand) {
                            // 竖屏单击画面播放/暂停（cheng 2027-01-01 定）
                            if (player.isPlaying) {
                                player.pause(); playing = false; showCtl = true
                            } else {
                                player.play(); playing = true; showCtl = false
                            }
                        } else {
                            // 横屏单击只出/藏顶栏底部，双击播放/暂停（cheng 2026-12-30 定）
                            val now = System.currentTimeMillis()
                            if (now - lastTapMs < 350) {
                                lastTapMs = 0L
                                if (player.isPlaying) {
                                    player.pause(); playing = false; showCtl = true
                                } else {
                                    player.play(); playing = true; showCtl = false
                                }
                            } else {
                                lastTapMs = now
                                showCtl = !showCtl
                            }
                        }
                    }
                }
            }
        )
        if (!playing && !st.playLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                DetailPlayIcon(44.dp, Color.White.copy(alpha = 0.65f))
            }
        }
        if (st.playLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = accent)
            }
        }
        if (st.playErr.isNotEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(st.playErr, color = Color.White, fontSize = 15.sp)
            }
        }
        // 弹幕（cheng 2026-12-29 定布局：默认关，顶栏开关）
        if (danmakuOn && danmakus.isNotEmpty()) {
            Box(
                Modifier.align(Alignment.Center).fillMaxWidth()
                    .aspectRatio(videoAspect).clipToBounds()
            ) {
                val laneMap = remember(danmakus) {
                    val freeAt = LongArray(5)
                    val map = HashMap<String, Int>()
                    danmakus.sortedBy { it.offsetMs }.forEach { d ->
                        var best = 0
                        for (i in 1 until 5) if (freeAt[i] < freeAt[best]) best = i
                        // 五条轨道都忙就跳过这条，不叠在一起
                        map[d.id] = if (freeAt[best] > d.offsetMs) -1 else best
                        // 同轨道下一条要等这条尾巴离开右边缘才进，避免重叠
                        val textW = d.text.length * 15f + 24f
                        val enterMs = (8000f * textW / (411f + textW)).toLong() + 400
                        freeAt[best] = maxOf(freeAt[best], d.offsetMs + enterMs)
                    }
                    map
                }
                val active = danmakus.filter { dmPos - it.offsetMs in 0..8000 }
                active.take(40).forEach { d ->
                    val frac = (dmPos - d.offsetMs) / 8000f
                    val textW = d.text.length * 15f + 24f
                    val lane = laneMap[d.id] ?: -1
                    if (lane < 0) return@forEach
                    Text(
                        d.text, color = Color.White.copy(alpha = 0.92f), fontSize = 14.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .offset(
                                x = (411f - frac * (411f + textW)).dp,
                                y = (12 + lane * 26).dp
                            )
                            .background(Color.Black.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }
        // 顶栏：返回、剧名＋第几集·最高分辨率、弹幕开关、收藏（播放时隐藏，只留全屏按钮）
        if (showCtl && !locked) Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = if (isLand) 16.dp else 44.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "‹", color = Color.White, fontSize = 30.sp,
                modifier = Modifier.offset(y = (-3).dp).clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { NativeDramaEngine.closePlay() }
                    .padding(horizontal = 8.dp)
            )
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.title, color = Color.White, fontSize = 16.sp,
                    fontWeight = FontWeight(600), maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "第${ep.number}集" + if (st.playDef.isNotEmpty()) " · ${st.playDef}" else "",
                    color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp
                )
            }
            if (!isLand) Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { danmakuOn = !danmakuOn }
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                DramaDanmakuIcon(danmakuOn, accent)
                Text(
                    if (danmakuOn) "弹幕开" else "弹幕关",
                    color = Color.White,
                    fontSize = 13.sp
                )
            }
            val fav = st.isFav(item.id)
            if (!isLand) Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { st.toggleFav(item) }
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                DramaStarIcon(fav)
                Text(
                    if (fav) "已收藏" else "收藏",
                    color = if (fav) Color(0xFFFA2D48) else Color.White,
                    fontSize = 13.sp
                )
            }
        }
        if (isLand && showCtl && !locked) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(top = 16.dp, end = 16.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(18.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        landscape = false
                        try {
                            (ctx as? android.app.Activity)?.requestedOrientation =
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        } catch (_: Exception) {
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 5.dp)
            ) {
                Text("⛶ 退出全屏", color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp)
            }
        }
        // 弹幕/收藏竖排在画面右侧（原锁位置，cheng 2026-12-31 定）
        if (isLand && showCtl && !locked) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 14.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { danmakuOn = !danmakuOn }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    DramaDanmakuIcon(danmakuOn, accent)
                    Text(if (danmakuOn) "弹幕开" else "弹幕关", color = Color.White, fontSize = 11.sp)
                }
                Spacer(Modifier.height(14.dp))
                val favR = st.isFav(item.id)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { st.toggleFav(item) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    DramaStarIcon(favR)
                    Text(
                        if (favR) "已收藏" else "收藏",
                        color = if (favR) Color(0xFFFA2D48) else Color.White, fontSize = 11.sp
                    )
                }
            }
        }
        // 锁屏按钮：画面左侧（横屏），白线图标无文字，平时显示；上锁后只留它
        if (isLand && lockShow) {
            Box(
                Modifier.align(Alignment.CenterStart).padding(start = 14.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { locked = !locked }
                    .padding(10.dp)
            ) {
                Canvas(Modifier.size(22.dp)) {
                    val w = size.width; val h = size.height
                    val sw = w * 0.09f
                    // 锁身
                    drawRoundRect(
                        Color.White,
                        androidx.compose.ui.geometry.Offset(w * 0.16f, h * 0.44f),
                        androidx.compose.ui.geometry.Size(w * 0.68f, h * 0.46f),
                        androidx.compose.ui.geometry.CornerRadius(w * 0.10f, w * 0.10f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = sw)
                    )
                    // 锁梁：上锁闭合，开锁右侧打开
                    if (locked) {
                        drawArc(
                            Color.White, 180f, 180f, false,
                            androidx.compose.ui.geometry.Offset(w * 0.28f, h * 0.12f),
                            androidx.compose.ui.geometry.Size(w * 0.44f, h * 0.52f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = sw)
                        )
                    } else {
                        drawArc(
                            Color.White, 180f, 140f, false,
                            androidx.compose.ui.geometry.Offset(w * 0.28f, h * 0.06f),
                            androidx.compose.ui.geometry.Size(w * 0.44f, h * 0.52f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = sw)
                        )
                    }
                    drawCircle(Color.White, w * 0.07f, androidx.compose.ui.geometry.Offset(w * 0.5f, h * 0.67f))
                }
            }
        }
        // 视频下全屏按钮（横屏退出全屏在右上角）
        if (!isLand && showCtl && !locked && videoAspect >= 1f) Box(
            Modifier.align(Alignment.Center).offset(y = 136.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Transparent)
                .border(
                    1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(18.dp)
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    landscape = !landscape
                    try {
                        (ctx as? android.app.Activity)?.requestedOrientation =
                            if (landscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    } catch (_: Exception) {
                    }
                }
                .padding(horizontal = 14.dp, vertical = 5.dp)
        ) {
            Text(if (landscape) "⛶ 退出全屏" else "⛶ 全屏", color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp)
        }
        // 底部：时间两头进度条中间＋选集栏（播放时隐藏）
        if (showCtl && !locked) Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = if (isLand) 12.dp else 15.dp)
        ) {
            val shownPos = if (seeking) seekPos else posMs
            val fracTarget = if (durMs > 0) (shownPos.toFloat() / durMs).coerceIn(0f, 1f) else 0f
            // 红头平滑：200ms 读数之间匀速滑过去，不跳格（cheng 2026-12-31）
            val fracAnim = remember(ep.id) { Animatable(0f) }
            LaunchedEffect(fracTarget, seeking) {
                if (seeking || kotlin.math.abs(fracTarget - fracAnim.value) > 0.05f) fracAnim.snapTo(fracTarget)
                else fracAnim.animateTo(fracTarget, tween(200, easing = LinearEasing))
            }
            val frac = fracAnim.value
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(fmtTime(shownPos), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, modifier = Modifier.width(30.dp))
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier.weight(1f).height(22.dp)
                        .pointerInput(durMs) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                // 照音乐页：拖动只记位置，松手才跳一次
                                fun dragAt(x: Float) {
                                    if (durMs > 0 && size.width > 0) {
                                        val f = (x / size.width).coerceIn(0f, 1f)
                                        seekPos = (durMs * f).toLong()
                                    }
                                }
                                seeking = true
                                dragAt(down.position.x)
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) break
                                    dragAt(ch.position.x)
                                    ch.consume()
                                }
                                player.seekTo(seekPos)
                                posMs = seekPos
                                seeking = false
                            }
                        },
                    contentAlignment = Alignment.CenterStart
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.3f))
                    )
                    Box(Modifier.fillMaxWidth(frac).height(3.dp).clip(RoundedCornerShape(2.dp)).background(accent))
                }
                Spacer(Modifier.width(10.dp))
                Text(fmtTime(durMs), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, modifier = Modifier.width(30.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
            Spacer(Modifier.height(14.dp))
            if (isLand) {
                Row(
                    Modifier.offset(y = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 上一集/播放/下一集：照 cheng 图样式（竖线＋三角）
                    Canvas(
                        Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                NativeDramaStore.episodes.firstOrNull { it.number == ep.number - 1 }
                                    ?.let { NativeDramaEngine.play(ctx, item, it) }
                            }
                            .padding(4.dp)
                    ) {
                        val w = size.width; val h = size.height
                        drawRect(Color.White, androidx.compose.ui.geometry.Offset(w*0.14f, h*0.22f), androidx.compose.ui.geometry.Size(w*0.10f, h*0.56f))
                        val tri = androidx.compose.ui.graphics.Path().apply {
                            moveTo(w*0.86f, h*0.20f); lineTo(w*0.86f, h*0.80f); lineTo(w*0.34f, h*0.50f); close()
                        }
                        drawPath(tri, Color.White)
                    }
                    Spacer(Modifier.width(28.dp))
                    Canvas(
                        Modifier.size(34.dp).clip(RoundedCornerShape(8.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                if (player.isPlaying) { player.pause(); playing = false }
                                else { player.play(); playing = true }
                            }
                            .padding(4.dp)
                    ) {
                        val w = size.width; val h = size.height
                        if (playing) {
                            drawRect(Color.White, androidx.compose.ui.geometry.Offset(w*0.24f, h*0.20f), androidx.compose.ui.geometry.Size(w*0.16f, h*0.60f))
                            drawRect(Color.White, androidx.compose.ui.geometry.Offset(w*0.60f, h*0.20f), androidx.compose.ui.geometry.Size(w*0.16f, h*0.60f))
                        } else {
                            val tri = androidx.compose.ui.graphics.Path().apply {
                                moveTo(w*0.28f, h*0.16f); lineTo(w*0.28f, h*0.84f); lineTo(w*0.84f, h*0.50f); close()
                            }
                            drawPath(tri, Color.White)
                        }
                    }
                    Spacer(Modifier.width(28.dp))
                    Canvas(
                        Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                NativeDramaStore.episodes.firstOrNull { it.number == ep.number + 1 }
                                    ?.let { NativeDramaEngine.play(ctx, item, it) }
                            }
                            .padding(4.dp)
                    ) {
                        val w = size.width; val h = size.height
                        drawRect(Color.White, androidx.compose.ui.geometry.Offset(w*0.76f, h*0.22f), androidx.compose.ui.geometry.Size(w*0.10f, h*0.56f))
                        val tri = androidx.compose.ui.graphics.Path().apply {
                            moveTo(w*0.14f, h*0.20f); lineTo(w*0.14f, h*0.80f); lineTo(w*0.66f, h*0.50f); close()
                        }
                        drawPath(tri, Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    // 选集栏缩短：箭头跟在集数后面
                    Row(
                        Modifier.clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { epSheet = true }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("选集", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight(600))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "第${ep.number}集 · 共${maxOf(item.epCount, NativeDramaStore.episodes.size)}集",
                            color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp
                        )
                        Spacer(Modifier.width(8.dp))
                        Canvas(Modifier.size(16.dp)) {
                            val sw = size.width * 0.12f
                            drawLine(Color.White.copy(alpha = 0.8f), androidx.compose.ui.geometry.Offset(size.width*0.15f, size.height*0.68f), androidx.compose.ui.geometry.Offset(size.width*0.5f, size.height*0.33f), sw, androidx.compose.ui.graphics.StrokeCap.Round)
                            drawLine(Color.White.copy(alpha = 0.8f), androidx.compose.ui.geometry.Offset(size.width*0.5f, size.height*0.33f), androidx.compose.ui.geometry.Offset(size.width*0.85f, size.height*0.68f), sw, androidx.compose.ui.graphics.StrokeCap.Round)
                        }
                    }
                }
            } else {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { epSheet = true }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Canvas(Modifier.size(20.dp)) {
                    val w = size.width; val h = size.height
                    drawRoundRect(Color.White, androidx.compose.ui.geometry.Offset(w*0.05f,h*0.14f), androidx.compose.ui.geometry.Size(w*0.9f,h*0.72f), androidx.compose.ui.geometry.CornerRadius(w*0.14f,w*0.14f), style = androidx.compose.ui.graphics.drawscope.Stroke(width = w*0.09f))
                    val tri = androidx.compose.ui.graphics.Path().apply {
                        moveTo(w*0.40f, h*0.34f); lineTo(w*0.40f, h*0.66f); lineTo(w*0.66f, h*0.50f); close()
                    }
                    drawPath(tri, Color.White)
                }
                Spacer(Modifier.width(8.dp))
                Text("选集", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight(600))
                Spacer(Modifier.width(12.dp))
                Text(
                    "第${ep.number}集 · 共${maxOf(item.epCount, NativeDramaStore.episodes.size)}集",
                    color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp
                )
                Spacer(Modifier.weight(1f))
                Canvas(Modifier.size(18.dp)) {
                    val sw = size.width * 0.12f
                    drawLine(Color.White.copy(alpha = 0.8f), androidx.compose.ui.geometry.Offset(size.width*0.15f, size.height*0.68f), androidx.compose.ui.geometry.Offset(size.width*0.5f, size.height*0.33f), sw, androidx.compose.ui.graphics.StrokeCap.Round)
                    drawLine(Color.White.copy(alpha = 0.8f), androidx.compose.ui.geometry.Offset(size.width*0.5f, size.height*0.33f), androidx.compose.ui.geometry.Offset(size.width*0.85f, size.height*0.68f), sw, androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
            }
        }
        // 选集弹层
        if (epSheet) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { epSheet = false }
            )
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                    .background(Color(0xFF1C1C1E))
                    .padding(horizontal = 16.dp, vertical = 16.dp)
            ) {
                Text(
                    "选集 · 共${maxOf(item.epCount, NativeDramaStore.episodes.size)}集",
                    color = Color.White, fontSize = 16.sp, fontWeight = FontWeight(600)
                )
                Spacer(Modifier.height(12.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(5),
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(NativeDramaStore.episodes) { e ->
                        val cur = e.number == ep.number
                        Box(
                            Modifier.clip(RoundedCornerShape(10.dp))
                                .background(if (cur) accent else Color.White.copy(alpha = 0.12f))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    epSheet = false
                                    if (!cur) NativeDramaEngine.play(ctx, item, e)
                                }
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "${e.number}",
                                color = Color.White, fontSize = 15.sp,
                                fontWeight = if (cur) FontWeight(700) else FontWeight(400)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun fmtTime(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun DramaDanmakuIcon(on: Boolean, accent: Color) {
    Canvas(Modifier.size(23.dp)) {
        val w = size.width; val h = size.height
        val bg = if (on) accent else Color.White
        drawRoundRect(
            color = bg,
            topLeft = androidx.compose.ui.geometry.Offset(w * 0.02f, h * 0.16f),
            size = androidx.compose.ui.geometry.Size(w * 0.96f, h * 0.68f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.18f, w * 0.18f)
        )
        val sw = w * 0.085f
        val fg = Color.Black.copy(alpha = 0.75f)
        drawLine(fg, androidx.compose.ui.geometry.Offset(w*0.20f,h*0.38f), androidx.compose.ui.geometry.Offset(w*0.80f,h*0.38f), sw, androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(fg, androidx.compose.ui.geometry.Offset(w*0.20f,h*0.62f), androidx.compose.ui.geometry.Offset(w*0.56f,h*0.62f), sw, androidx.compose.ui.graphics.StrokeCap.Round)
        drawCircle(fg, w*0.045f, androidx.compose.ui.geometry.Offset(w*0.72f,h*0.62f))
    }
}

@Composable
private fun DramaStarIcon(filled: Boolean) {
    Canvas(Modifier.size(23.dp)) {
        val w = size.width; val h = size.height
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.5f, h * 0.88f)
            cubicTo(w * 0.08f, h * 0.60f, w * 0.02f, h * 0.38f, w * 0.10f, h * 0.24f)
            cubicTo(w * 0.19f, h * 0.09f, w * 0.40f, h * 0.08f, w * 0.5f, h * 0.24f)
            cubicTo(w * 0.60f, h * 0.08f, w * 0.81f, h * 0.09f, w * 0.90f, h * 0.24f)
            cubicTo(w * 0.98f, h * 0.38f, w * 0.92f, h * 0.60f, w * 0.5f, h * 0.88f)
            close()
        }
        if (filled) {
            drawPath(path, Color(0xFFFA2D48))
        } else {
            drawPath(
                path, Color.White,
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = w * 0.09f,
                    join = androidx.compose.ui.graphics.StrokeJoin.Round
                )
            )
        }
    }
}
