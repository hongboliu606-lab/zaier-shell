package com.zaier.shell

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * 语音翻译插件:EXO 播放时用 TeeAudioProcessor 抓解码后的声音(不用录音权限),
 * Vosk 离线识别外语(英/日/韩小模型,首次开启下载一次,走国内镜像优先),
 * ML Kit 离线翻成中文,底部字幕显示。说话到出字幕约延迟 2~4 秒。
 * 只对 EXO 内核有效(IJK/MPV 抓不到声音);背景音乐/多人抢话识别会打折。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object VoiceTranslate {

    data class Lang(val code: String, val name: String, val zip: String,
                    val translateLang: String, val sizeMb: Int)

    val LANGS = listOf(
        Lang("ja", "日语", "vosk-model-small-ja-0.22.zip",
            TranslateLanguage.JAPANESE, 48),
        Lang("en", "英语", "vosk-model-small-en-us-0.15.zip",
            TranslateLanguage.ENGLISH, 40),
        Lang("ko", "韩语", "vosk-model-small-ko-0.22.zip",
            TranslateLanguage.KOREAN, 82))

    fun langOf(ctx: Context): Lang {
        val code = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getString("voice_lang", "ja") ?: "ja"
        return LANGS.firstOrNull { it.code == code } ?: LANGS[0]
    }

    fun isOn(ctx: Context): Boolean =
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getBoolean("voice_translate_on", false)

    /** 字幕翻译开关(字幕轨+烧死OCR),和语音分开;没设过跟语音开关走。 */
    fun isSubOn(ctx: Context): Boolean =
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getBoolean("sub_translate_on", isOn(ctx))

    fun setSubOn(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE).edit()
            .putBoolean("sub_translate_on", on).apply()
    }

    @Volatile var enabled = false
        private set
    /** 字幕回调(主线程):中文译文。 */
    @Volatile var onSubtitle: ((String) -> Unit)? = null
    /** 状态回调(主线程):下载模型/准备好/失败原因。 */
    @Volatile var onStatus: ((String) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val queue = LinkedBlockingQueue<ByteArray>(240)
    @Volatile private var workerRunning = false
    @Volatile private var curLangCode = ""
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var translator: Translator? = null
    @Volatile private var translatorReady = false

    // ---------- 音频抓取:EXO 解码后 PCM 分一路出来 ----------
    private var tapRate = 0
    private var tapChannels = 0
    private var tapEncoding = 0
    private val pending = java.io.ByteArrayOutputStream()

    private val sink = object : TeeAudioProcessor.AudioBufferSink {
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            tapRate = sampleRateHz; tapChannels = channelCount; tapEncoding = encoding
            synchronized(pending) { pending.reset() }
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            if (!enabled) return
            if (tapEncoding != C.ENCODING_PCM_16BIT || tapRate <= 0 ||
                tapChannels <= 0) return
            try {
                val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                val frames = dup.remaining() / (2 * tapChannels)
                if (frames <= 0) return
                // 多声道混成单声道
                val mono = ShortArray(frames)
                for (i in 0 until frames) {
                    var sum = 0
                    for (c in 0 until tapChannels) sum += dup.short.toInt()
                    mono[i] = (sum / tapChannels).toShort()
                }
                // 重采样到 16000(Vosk 要的采样率)
                val outFrames = (frames.toDouble() * 16000 / tapRate).roundToInt()
                if (outFrames <= 0) return
                val bytes = ByteArray(outFrames * 2)
                for (i in 0 until outFrames) {
                    val src = (i.toDouble() * tapRate / 16000).toInt()
                        .coerceAtMost(frames - 1)
                    val v = mono[src].toInt()
                    bytes[i * 2] = (v and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                }
                synchronized(pending) {
                    pending.write(bytes)
                    // 攒够约 0.25 秒再喂识别,别太碎
                    if (pending.size() >= 8000) {
                        val chunk = pending.toByteArray(); pending.reset()
                        if (!queue.offer(chunk)) { queue.poll(); queue.offer(chunk) }
                    }
                }
            } catch (e: Exception) { }
        }
    }

    /** 带声音抓取的渲染工厂,EXO 建播放器时用它(详情小屏+全屏都装)。 */
    fun renderersFactory(ctx: Context): DefaultRenderersFactory =
        object : DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(context: Context,
                                        enableFloatOutput: Boolean,
                                        enableAudioTrackPlaybackParams: Boolean): AudioSink {
                return DefaultAudioSink.Builder(context)
                    // 关浮点输出,保证抓到的是 16 位 PCM
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(TeeAudioProcessor(sink)))
                    .build()
            }
        }

    // ---------- 开关 ----------
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        enabled = true
        queue.clear()
        if (workerRunning) return
        workerRunning = true
        thread(name = "voice-translate") {
            try { runWorker(app) } catch (e: Exception) {
                status("语音翻译出错:${e.message ?: "未知"}")
            } finally { workerRunning = false }
        }
    }

    fun stop() {
        enabled = false
        queue.clear()
        main.post { onSubtitle?.invoke("") }
    }

    private fun status(s: String) { main.post { onStatus?.invoke(s) } }
    private fun subtitle(s: String) { main.post { onSubtitle?.invoke(s) } }

    private fun runWorker(ctx: Context) {
        val lang = langOf(ctx)
        if (curLangCode != lang.code || recognizer == null) {
            // 换语言/首次:关旧的,下模型,建识别器和翻译器
            try { recognizer?.close() } catch (e: Exception) { }
            try { model?.close() } catch (e: Exception) { }
            try { translator?.close() } catch (e: Exception) { }
            recognizer = null; model = null; translator = null
            translatorReady = false
            val dir = ensureModel(ctx, lang) ?: run {
                status("语音翻译模型下载失败,检查网络后再开一次")
                enabled = false; return
            }
            status("语音翻译准备中…")
            model = Model(dir.absolutePath)
            recognizer = Recognizer(model, 16000f)
            curLangCode = lang.code
            val opts = TranslatorOptions.Builder()
                .setSourceLanguage(lang.translateLang)
                .setTargetLanguage(TranslateLanguage.CHINESE)
                .build()
            translator = Translation.getClient(opts)
            translator?.downloadModelIfNeeded(DownloadConditions.Builder().build())
                ?.addOnSuccessListener {
                    translatorReady = true
                    status("语音翻译已开(${lang.name}→中文,延迟约2~4秒)")
                }
                ?.addOnFailureListener {
                    status("翻译模型下载失败,先显示原文;开代理后再试")
                }
            status("语音翻译已开(${lang.name}→中文,延迟约2~4秒)")
        }
        val rec = recognizer ?: return
        var lastPartial = ""
        var lastPartialAt = 0L
        while (enabled) {
            val chunk = queue.poll(300, TimeUnit.MILLISECONDS) ?: continue
            val isFinal = try {
                rec.acceptWaveForm(chunk, chunk.size)
            } catch (e: Exception) { false }
            if (isFinal) {
                val text = parseText(rec.result, "text")
                lastPartial = ""
                if (text.isNotBlank()) translateAndShow(text)
            } else {
                val now = System.currentTimeMillis()
                // 半句也翻,节流 900ms,字幕跟得上说话
                if (now - lastPartialAt > 900) {
                    val partial = parseText(rec.partialResult, "partial")
                    if (partial.isNotBlank() && partial != lastPartial) {
                        lastPartial = partial; lastPartialAt = now
                        translateAndShow(partial)
                    }
                }
            }
        }
    }

    private fun parseText(json: String?, key: String): String = try {
        JSONObject(json ?: "{}").optString(key, "").trim()
    } catch (e: Exception) { "" }

    // ---------- 字幕文本翻译:视频自带字幕轨/烧死字幕OCR共用 ----------
    private val textTranslators = HashMap<String, Translator>()
    private val textReady = HashSet<String>()
    private var langId: com.google.mlkit.nl.languageid.LanguageIdentifier? = null

    /** 把一句外语字幕翻成中文(主线程回调);中文原样回,认不出/翻不了回原文。 */
    fun translateText(ctx: Context, text: String, cb: (String) -> Unit) {
        val t = text.trim()
        if (t.isEmpty()) { cb(t); return }
        // 先按文字系统粗判:假名=日语,谚文=韩语,西里尔=俄语,汉字为主=中文不翻
        var kana = 0; var hangul = 0; var cyr = 0; var cjk = 0; var latin = 0
        for (ch in t) when (ch.code) {
            in 0x3040..0x30FF -> kana++
            in 0xAC00..0xD7A3 -> hangul++
            in 0x0400..0x04FF -> cyr++
            in 0x4E00..0x9FFF -> cjk++
            in 0x41..0x7A -> latin++
        }
        val scriptLang = when {
            kana > 0 -> TranslateLanguage.JAPANESE
            hangul > 0 -> TranslateLanguage.KOREAN
            cyr > 0 -> TranslateLanguage.RUSSIAN
            cjk > 0 && latin == 0 -> null // 中文字幕不翻
            else -> "" // 拉丁字母:交给语言识别分英/法/德/西…
        }
        if (scriptLang == null) { main.post { cb(t) }; return }
        if (scriptLang.isNotEmpty()) { doTranslate(scriptLang, t, cb); return }
        try {
            val id = langId ?: com.google.mlkit.nl.languageid
                .LanguageIdentification.getClient().also { langId = it }
            id.identifyLanguage(t)
                .addOnSuccessListener { code ->
                    val lang = if (code == "und" || code.startsWith("zh"))
                        TranslateLanguage.ENGLISH else code
                    doTranslate(lang, t, cb)
                }
                .addOnFailureListener { doTranslate(TranslateLanguage.ENGLISH, t, cb) }
        } catch (e: Exception) { doTranslate(TranslateLanguage.ENGLISH, t, cb) }
    }

    // 译文缓存:同一句不重复翻(字幕轨/OCR会反复送同一句)
    private val transCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>) =
            size > 200
    }
    private val modelDownloading = HashSet<String>()
    @Volatile private var modelFailNoted = false
    @Volatile private var appCtx: Context? = null

    /** 提前下离线翻译模型(开字幕翻译时调):英文+当前语音语言。
     *  ML Kit 模型从谷歌下,国内直连常失败——失败明说,并走在线翻译兜底。 */
    fun prepareModels(ctx: Context) {
        appCtx = ctx.applicationContext
        // 提示只第一次出,记住已提示,不反复弹(爸爸反馈)
        val langs = linkedSetOf(TranslateLanguage.ENGLISH, langOf(ctx).translateLang)
        for (lang in langs) ensureTextModel(lang)
        // 提前拿必应在线翻译令牌:第一句字幕不用等拿令牌那一趟
        thread(name = "sub-translate-prewarm") {
            try { if (bingToken.isEmpty()) fetchBingToken() } catch (e: Exception) { }
        }
    }

    private fun ensureTextModel(lang: String) {
        synchronized(textReady) { if (textReady.contains(lang)) return }
        synchronized(modelDownloading) {
            if (!modelDownloading.add(lang)) return
        }
        try {
            val tr = synchronized(textTranslators) {
                textTranslators.getOrPut(lang) {
                    Translation.getClient(TranslatorOptions.Builder()
                        .setSourceLanguage(lang)
                        .setTargetLanguage(TranslateLanguage.CHINESE).build())
                }
            }
            val pf = appCtx?.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            if (pf?.getBoolean("trans_model_noted", false) != true) {
                pf?.edit()?.putBoolean("trans_model_noted", true)?.apply()
                status("字幕翻译模型下载中(约30MB,只下一次),先用在线翻译…")
            }
            tr.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener {
                    synchronized(modelDownloading) { modelDownloading.remove(lang) }
                    synchronized(textReady) { textReady.add(lang) }
                    appCtx?.getSharedPreferences("zaier", Context.MODE_PRIVATE)
                        ?.edit()?.putBoolean("trans_model_ready_$lang", true)?.apply()
                    if (!modelFailNoted) status("字幕翻译模型已就绪,离线也能翻")
                }
                .addOnFailureListener { e ->
                    synchronized(modelDownloading) { modelDownloading.remove(lang) }
                    if (!modelFailNoted) {
                        modelFailNoted = true
                        status("离线翻译模型下载失败(${e.message ?: "网络"})," +
                            "已改在线翻译;开代理后重开字幕翻译可再下")
                    }
                }
        } catch (e: Exception) {
            synchronized(modelDownloading) { modelDownloading.remove(lang) }
        }
    }

    private fun doTranslate(lang: String, t: String, cb: (String) -> Unit) {
        val key = "$lang|$t"
        synchronized(transCache) { transCache[key] }?.let {
            main.post { cb(it) }; return
        }
        fun done(zh: String) {
            val v = zh.ifBlank { t }
            if (v != t) synchronized(transCache) { transCache[key] = v }
            main.post { cb(v) }
        }
        // 上次已下好模型:直接走离线,不用每开一次先在线翻一句
        if (appCtx?.getSharedPreferences("zaier", Context.MODE_PRIVATE)
                ?.getBoolean("trans_model_ready_$lang", false) == true)
            synchronized(textReady) { textReady.add(lang) }
        // 离线模型没就绪:后台下模型,这句先在线翻,不等、不默默显示英文
        if (!synchronized(textReady) { textReady.contains(lang) }) {
            ensureTextModel(lang)
            onlineTranslate(lang, t) { zh -> done(zh ?: t) }
            return
        }
        try {
            val tr = synchronized(textTranslators) {
                textTranslators.getOrPut(lang) {
                    Translation.getClient(TranslatorOptions.Builder()
                        .setSourceLanguage(lang)
                        .setTargetLanguage(TranslateLanguage.CHINESE).build())
                }
            }
            tr.translate(t)
                .addOnSuccessListener { zh ->
                    if (zh.isNotBlank() && zh != t) done(zh)
                    else onlineTranslate(lang, t) { o -> done(o ?: zh.ifBlank { t }) }
                }
                .addOnFailureListener {
                    onlineTranslate(lang, t) { o -> done(o ?: t) }
                }
        } catch (e: Exception) {
            onlineTranslate(lang, t) { o -> done(o ?: t) }
        }
    }

    /** 在线翻译兜底:谷歌免费接口(走爸爸代理)→MyMemory;都失败回 null。
     *  离线模型下不下来时靠它出中文,不再一直英文。 */
    private fun onlineTranslate(lang: String, t: String, cb: (String?) -> Unit) {
        thread(name = "sub-translate-online") {
            // 必应和谷歌并行抢答,谁先出中文用谁:以前串行等必应
            // 拿令牌+超时,字幕早换下一句了,看着就是一直英文
            val latch = java.util.concurrent.CountDownLatch(2)
            val result = java.util.concurrent.atomic.AtomicReference<String?>(null)
            fun offer(zh: String?) {
                if (!zh.isNullOrBlank() && zh != t)
                    result.compareAndSet(null, zh)
                latch.countDown()
            }
            thread(name = "sub-bing") {
                offer(try { bingTranslate(lang, t) } catch (e: Exception) { null })
            }
            thread(name = "sub-google") {
                offer(try {
                    val q = java.net.URLEncoder.encode(t, "UTF-8")
                    val body = httpGet("https://translate.googleapis.com/" +
                        "translate_a/single?client=gtx&sl=$lang&tl=zh-CN&dt=t&q=$q")
                    val arr = org.json.JSONArray(body).getJSONArray(0)
                    val sb = StringBuilder()
                    for (i in 0 until arr.length())
                        sb.append(arr.getJSONArray(i).optString(0))
                    sb.toString().trim().ifBlank { null }
                } catch (e: Exception) { null })
            }
            // 最多等 6 秒:先到的中文立刻用,不等慢的那个
            val deadline = System.currentTimeMillis() + 6000
            while (result.get() == null && latch.count > 0 &&
                System.currentTimeMillis() < deadline)
                latch.await(200, TimeUnit.MILLISECONDS)
            var zh = result.get()
            if (zh == null) {
                try {
                    val q = java.net.URLEncoder.encode(t, "UTF-8")
                    val body = httpGet("https://api.mymemory.translated.net/" +
                        "get?q=$q&langpair=$lang%7Czh-CN")
                    val r = JSONObject(body).optJSONObject("responseData")
                        ?.optString("translatedText", "")?.trim()
                    if (!r.isNullOrBlank() && !r.contains("MYMEMORY WARNING") &&
                        !r.contains("QUERY LENGTH LIMIT")) zh = r
                } catch (e: Exception) { }
            }
            if (zh == null && !modelFailNoted) {
                modelFailNoted = true
                status("字幕翻译没通:离线模型和在线翻译都连不上," +
                    "检查网络/开代理后再试")
            }
            val v = zh
            main.post { cb(v) }
        }
    }

    // 必应网页翻译:先打开翻译页拿 IG/token/cookie,再 POST 句子;token 缓存复用,失效重拿
    @Volatile private var bingIg = ""
    @Volatile private var bingKey = ""
    @Volatile private var bingToken = ""
    @Volatile private var bingCookie = ""
    @Volatile private var bingHost = "www.bing.com"

    private fun bingTranslate(lang: String, t: String): String? {
        repeat(2) { attempt ->
            if (bingToken.isEmpty() || attempt > 0) fetchBingToken()
            if (bingToken.isEmpty()) return null
            val from = when (lang) {
                "zh" -> "zh-Hans"; else -> lang
            }
            val body = "fromLang=" + java.net.URLEncoder.encode(from, "UTF-8") +
                "&to=zh-Hans&text=" + java.net.URLEncoder.encode(t, "UTF-8") +
                "&token=" + java.net.URLEncoder.encode(bingToken, "UTF-8") +
                "&key=" + bingKey +
                "&tryFetchingGenderDebiasedTranslations=true"
            val conn = URL("https://$bingHost/ttranslatev3?isVertical=1&&" +
                "IG=$bingIg&IID=translator.5023.1")
                .openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 6000; conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                "Chrome/120 Mobile Safari/537.36")
            conn.setRequestProperty("Content-Type",
                "application/x-www-form-urlencoded")
            conn.setRequestProperty("Referer", "https://$bingHost/translator")
            if (bingCookie.isNotEmpty())
                conn.setRequestProperty("Cookie", bingCookie)
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode in 200..299) {
                val resp = conn.inputStream.bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                val zh = try {
                    org.json.JSONArray(resp).getJSONObject(0)
                        .getJSONArray("translations").getJSONObject(0)
                        .optString("text", "").trim()
                } catch (e: Exception) { "" }
                if (zh.isNotBlank() && zh != t) return zh
            }
            bingToken = "" // token 失效,下一轮重拿
        }
        return null
    }

    private fun fetchBingToken() {
        for (host in listOf("www.bing.com", "cn.bing.com")) {
            try {
                val conn = URL("https://$host/translator")
                    .openConnection() as HttpURLConnection
                conn.connectTimeout = 6000; conn.readTimeout = 8000
                conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                    "Chrome/120 Mobile Safari/537.36")
                conn.setRequestProperty("Accept-Language", "zh-CN")
                if (conn.responseCode !in 200..299) continue
                val cookies = conn.headerFields["Set-Cookie"]
                    ?.joinToString("; ") { it.substringBefore(";") } ?: ""
                val html = conn.inputStream.bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                val ig = Regex("IG:\"([^\"]+)\"").find(html)?.groupValues?.get(1)
                val m = Regex("params_AbusePreventionHelper\\s*=\\s*" +
                    "\\[(\\d+),\"([^\"]+)\"").find(html)
                if (!ig.isNullOrEmpty() && m != null) {
                    bingHost = host; bingIg = ig
                    bingKey = m.groupValues[1]; bingToken = m.groupValues[2]
                    bingCookie = cookies
                    return
                }
            } catch (e: Exception) { }
        }
    }

    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 6000; conn.readTimeout = 6000
        conn.setRequestProperty("User-Agent",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile")
        if (conn.responseCode !in 200..299)
            throw Exception("HTTP ${conn.responseCode}")
        return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun translateAndShow(text: String) {
        val tr = translator
        val lang = LANGS.firstOrNull { it.code == curLangCode }?.translateLang
            ?: TranslateLanguage.JAPANESE
        if (tr == null || !translatorReady) {
            // 离线模型没就绪:在线翻,不默默显示外语原文
            onlineTranslate(lang, text) { zh ->
                if (enabled) subtitle(zh ?: text)
            }
            return
        }
        tr.translate(text)
            .addOnSuccessListener { zh ->
                if (enabled && zh.isNotBlank()) subtitle(zh)
            }
            .addOnFailureListener {
                onlineTranslate(lang, text) { zh ->
                    if (enabled) subtitle(zh ?: text)
                }
            }
    }

    // ---------- 模型下载(国内镜像优先,只下一次) ----------
    private fun modelDir(ctx: Context, lang: Lang) =
        File(ctx.filesDir, "voice/${lang.zip.removeSuffix(".zip")}")

    fun modelReady(ctx: Context, lang: Lang): Boolean =
        File(modelDir(ctx, lang), "am/final.mdl").exists()

    private fun ensureModel(ctx: Context, lang: Lang): File? {
        val dir = modelDir(ctx, lang)
        if (modelReady(ctx, lang)) return dir
        val urls = listOf(
            // 国内镜像优先(hf-mirror),再官方和原站
            "https://hf-mirror.com/rhasspy/vosk-models/resolve/main/" +
                "${lang.code}/${lang.zip}",
            "https://huggingface.co/rhasspy/vosk-models/resolve/main/" +
                "${lang.code}/${lang.zip}",
            "https://alphacephei.com/vosk/models/${lang.zip}")
        val zipFile = File(ctx.cacheDir, lang.zip)
        var downloaded = false
        for (u in urls) {
            if (!enabled) return null
            try {
                status("语音翻译模型下载中(约${lang.sizeMb}MB,只下一次)…")
                download(u, zipFile) { pct ->
                    status("语音翻译模型下载中 $pct%(约${lang.sizeMb}MB,只下一次)")
                }
                downloaded = zipFile.length() > 1_000_000
                if (downloaded) break
            } catch (e: Exception) { }
        }
        if (!downloaded) return null
        status("语音翻译模型解压中…")
        return try {
            unzipStripTop(zipFile, dir)
            zipFile.delete()
            if (modelReady(ctx, lang)) dir else null
        } catch (e: Exception) { null }
    }

    private fun download(url: String, out: File, progress: (Int) -> Unit) {
        var conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15000; conn.readTimeout = 30000
        conn.setRequestProperty("User-Agent",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile")
        if (conn.responseCode !in 200..299)
            throw Exception("HTTP ${conn.responseCode}")
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            out.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var done = 0L; var lastPct = -1
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    output.write(buf, 0, n); done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct != lastPct && pct % 5 == 0) {
                            lastPct = pct; progress(pct)
                        }
                    }
                }
            }
        }
    }

    private fun unzipStripTop(zip: File, dest: File) {
        dest.mkdirs()
        ZipInputStream(zip.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                // 去掉 zip 里最外层文件夹名
                val rel = entry.name.substringAfter('/', "")
                if (rel.isNotEmpty() && !rel.contains("..")) {
                    val f = File(dest, rel)
                    if (entry.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { zis.copyTo(it) }
                    }
                }
                zis.closeEntry(); entry = zis.nextEntry
            }
        }
    }
}
