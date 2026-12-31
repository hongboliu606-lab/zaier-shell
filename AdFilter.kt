package com.zaier.shell

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI

/**
 * 播放层去广告(爸爸要求「AI 去广告」,先说清边界):
 * 能去掉的是插进 m3u8 清单的广告段——片头/片中插入段通常有
 * #EXT-X-DISCONTINUITY 分隔、和正片不同域名、总时长短,或带
 * CUE-OUT/SCTE35 标记、广告路径特征。播放前把这些分片从清单里
 * 摘掉,播放器根本播不到,等于自动跳过。
 * 去不掉的是烧死在视频画面里的广告水印(棋牌广告那种),那是
 * 画面像素,实时擦除做不到,不假装。
 * 拿不准的不跳:只摘「短插入段+异域名/强特征」的,摘除比例
 * 超过四成就放弃过滤,免得误杀正片。设置→播放设置可关。
 */
object AdFilter {

    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getBoolean("adblock", true)

    /** 最近一次摘掉广告的提示,详情/全屏消费一次后清空。 */
    @Volatile
    private var notice: String? = null

    fun consumeNotice(): String? {
        val n = notice
        notice = null
        return n
    }

    /** 包一层数据源:只拦 m3u8 清单请求过滤广告段,其余原样透传。 */
    fun wrap(ctx: Context, upstream: DataSource.Factory): DataSource.Factory {
        val appCtx = ctx.applicationContext
        return DataSource.Factory { FilteringDataSource(appCtx, upstream) }
    }

    private fun looksLikePlaylist(uri: Uri): Boolean {
        val u = uri.toString().lowercase()
        return u.contains(".m3u8") || u.contains("/m3u8/") || u.contains("type=m3u8")
    }

    private class FilteringDataSource(
        private val ctx: Context,
        private val upstreamFactory: DataSource.Factory
    ) : DataSource {
        private val listeners = mutableListOf<TransferListener>()
        private var delegate: DataSource? = null
        private var memory: ByteArray? = null
        private var memPos = 0
        private var memEnd = 0
        private var openedUri: Uri? = null
        private var responseHeaders: MutableMap<String, MutableList<String>> = mutableMapOf()

        override fun addTransferListener(transferListener: TransferListener) {
            listeners.add(transferListener)
            delegate?.addTransferListener(transferListener)
        }

        @Throws(IOException::class)
        override fun open(dataSpec: DataSpec): Long {
            openedUri = dataSpec.uri
            if (!enabled(ctx) || !looksLikePlaylist(dataSpec.uri)) {
                val ds = upstreamFactory.createDataSource()
                listeners.forEach { ds.addTransferListener(it) }
                delegate = ds
                val len = ds.open(dataSpec)
                responseHeaders = ds.responseHeaders
                return len
            }
            // 清单请求:整份读下来过滤再喂播放器(清单通常几十 KB)
            val ds = upstreamFactory.createDataSource()
            listeners.forEach { ds.addTransferListener(it) }
            try {
                val full = dataSpec.buildUpon()
                    .setPosition(0)
                    .setLength(C.LENGTH_UNSET.toLong())
                    .build()
                ds.open(full)
                responseHeaders = ds.responseHeaders
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (true) {
                    val n = ds.read(buf, 0, buf.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    out.write(buf, 0, n)
                    if (out.size() > 8 * 1024 * 1024) break // 异常大就原样给
                }
                var bytes = out.toByteArray()
                val text = String(bytes, Charsets.UTF_8)
                if (text.contains("#EXTM3U") && text.contains("#EXTINF")) {
                    val (filtered, removedSec) = filterPlaylist(text, dataSpec.uri.toString())
                    if (removedSec > 0) {
                        bytes = filtered.toByteArray(Charsets.UTF_8)
                        notice = "已跳过广告约 ${removedSec.toInt()} 秒"
                    }
                }
                memory = bytes
                memPos = dataSpec.position.toInt().coerceIn(0, bytes.size)
                memEnd = if (dataSpec.length == C.LENGTH_UNSET.toLong()) bytes.size
                    else minOf(bytes.size, memPos + dataSpec.length.toInt())
                return (memEnd - memPos).toLong()
            } finally {
                try { ds.close() } catch (e: Exception) { }
            }
        }

        @Throws(IOException::class)
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val mem = memory
            if (mem != null) {
                if (length == 0) return 0
                if (memPos >= memEnd) return C.RESULT_END_OF_INPUT
                val n = minOf(length, memEnd - memPos)
                System.arraycopy(mem, memPos, buffer, offset, n)
                memPos += n
                return n
            }
            return delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
        }

        override fun getUri(): Uri? = delegate?.uri ?: openedUri

        override fun getResponseHeaders(): MutableMap<String, MutableList<String>> =
            delegate?.responseHeaders ?: responseHeaders

        @Throws(IOException::class)
        override fun close() {
            try { delegate?.close() } catch (e: Exception) { }
            delegate = null
            memory = null
        }
    }

    // ---------- 清单过滤 ----------

    private class Segment(
        val tags: MutableList<String>, // EXTINF/DISCONTINUITY/KEY/MAP 等前置标签
        val uri: String,
        val duration: Double,
        var group: Int
    )

    private val STRONG_AD_RE = Regex(
        """doubleclick|googlesyndication|googleads|advert|guanggao|""" +
            """pre[-_]?roll|mid[-_]?roll|post[-_]?roll|sponsor|""" +
            """(^|[/_.\-])ads?([/_.\-]|$)|/gg/|qipai|casino|betting""",
        RegexOption.IGNORE_CASE
    )

    private fun hostOf(uri: String, base: String): String {
        return try {
            val abs = URI(base).resolve(uri)
            (abs.host ?: "").lowercase()
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * 过滤媒体清单里的广告段,返回(新清单, 摘掉秒数)。
     * 判定:按 DISCONTINUITY 分组,总时长最大的组是正片;
     * 其它组同时满足「短(≤60秒且不到正片三分之一)」和
     * 「域名与正片不同或带强广告特征/CUE 标记」才摘。
     * 没有 DISCONTINUITY 时只摘带强特征的单个分片。
     */
    fun filterPlaylist(text: String, baseUri: String): Pair<String, Double> {
        val lines = text.lines()
        val header = mutableListOf<String>()
        val segments = mutableListOf<Segment>()
        var footer = mutableListOf<String>()
        var pendingTags = mutableListOf<String>()
        var pendingDur = 0.0
        var group = 0
        var seenSegment = false
        var inFooter = false
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (inFooter) { footer.add(line); continue }
            when {
                line.startsWith("#EXT-X-ENDLIST") -> { inFooter = true; footer.add(line) }
                line.startsWith("#EXTINF") -> {
                    pendingTags.add(line)
                    pendingDur = line.substringAfter(":").substringBefore(",")
                        .toDoubleOrNull() ?: 0.0
                }
                line.startsWith("#EXT-X-DISCONTINUITY") && !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE") -> {
                    if (seenSegment) group++
                    pendingTags.add(line)
                }
                line.startsWith("#") -> {
                    if (!seenSegment && pendingTags.isEmpty() &&
                        !line.startsWith("#EXT-X-KEY") && !line.startsWith("#EXT-X-MAP")
                    ) header.add(line) else pendingTags.add(line)
                }
                else -> {
                    seenSegment = true
                    segments.add(Segment(pendingTags, line, pendingDur, group))
                    pendingTags = mutableListOf()
                    pendingDur = 0.0
                }
            }
        }
        if (segments.size < 3) return text to 0.0

        val totalDur = segments.sumOf { it.duration }
        if (totalDur <= 0) return text to 0.0
        val groups = segments.groupBy { it.group }
        val mainGroup = groups.maxByOrNull { (_, segs) -> segs.sumOf { it.duration } }?.key
            ?: return text to 0.0
        val mainDur = groups[mainGroup]!!.sumOf { it.duration }
        val mainHosts = groups[mainGroup]!!.map { hostOf(it.uri, baseUri) }
            .filter { it.isNotEmpty() }.toSet()

        fun segStrongAd(seg: Segment): Boolean {
            if (STRONG_AD_RE.containsMatchIn(seg.uri)) return true
            return seg.tags.any {
                it.startsWith("#EXT-X-CUE-OUT") || it.startsWith("#EXT-X-SCTE35") ||
                    (it.startsWith("#EXT-X-DATERANGE") &&
                        (it.contains("SCTE35", true) || it.contains("ad", true)))
            }
        }

        val remove = mutableSetOf<Segment>()
        if (groups.size > 1) {
            for ((g, segs) in groups) {
                if (g == mainGroup) continue
                val gDur = segs.sumOf { it.duration }
                val hosts = segs.map { hostOf(it.uri, baseUri) }
                    .filter { it.isNotEmpty() }.toSet()
                val foreignHost = hosts.isNotEmpty() && mainHosts.isNotEmpty() &&
                    hosts.intersect(mainHosts).isEmpty()
                val strong = segs.any { segStrongAd(it) }
                val shortInsert = gDur <= 60.0 && mainDur >= 60.0 && gDur * 3 <= mainDur
                if (shortInsert && (foreignHost || strong)) remove.addAll(segs)
                else if (strong && gDur <= 90.0 && gDur * 3 <= mainDur) remove.addAll(segs)
            }
        } else {
            // 无插入段分隔:只摘强特征分片,且摘完不伤筋动骨
            val strongSegs = segments.filter { segStrongAd(it) }
            if (strongSegs.isNotEmpty() &&
                strongSegs.sumOf { it.duration } * 4 <= totalDur
            ) remove.addAll(strongSegs)
        }
        if (remove.isEmpty()) return text to 0.0
        val removedDur = remove.sumOf { it.duration }
        if (removedDur > totalDur * 0.4 || remove.size >= segments.size) return text to 0.0

        val out = StringBuilder()
        header.forEach { out.append(it).append('\n') }
        var lastKey: String? = null
        var lastMap: String? = null
        var emittedAny = false
        var prevKeptGroup = -1
        for (seg in segments) {
            seg.tags.firstOrNull { it.startsWith("#EXT-X-KEY") }?.let { lastKey = it }
            seg.tags.firstOrNull { it.startsWith("#EXT-X-MAP") }?.let { lastMap = it }
            if (seg in remove) continue
            val tags = seg.tags.filter {
                !it.startsWith("#EXT-X-DISCONTINUITY") ||
                    it.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE")
            }.filter {
                !it.startsWith("#EXT-X-CUE") && !it.startsWith("#EXT-X-SCTE35")
            }.toMutableList()
            // 跨组保留段之间补一个 DISCONTINUITY,时间戳不乱
            if (emittedAny && seg.group != prevKeptGroup) {
                out.append("#EXT-X-DISCONTINUITY\n")
            }
            // 被摘段里定义的 KEY/MAP 若后续段没自带,补回去免得解不了
            if (tags.none { it.startsWith("#EXT-X-KEY") } && lastKey != null &&
                segments.any { it in remove }
            ) tags.add(0, lastKey!!)
            if (tags.none { it.startsWith("#EXT-X-MAP") } && lastMap != null &&
                segments.any { it in remove }
            ) tags.add(0, lastMap!!)
            tags.forEach { out.append(it).append('\n') }
            out.append(seg.uri).append('\n')
            emittedAny = true
            prevKeptGroup = seg.group
        }
        footer.forEach { out.append(it).append('\n') }
        return out.toString() to removedDur
    }
}
