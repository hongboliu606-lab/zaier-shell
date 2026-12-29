package com.github.catvod.bean

import com.github.catvod.utils.Trans
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import org.json.JSONObject
import java.util.LinkedHashMap

/**
 * CatVod 壳子兼容 bean 层:guard 解密载荷/普通 jar 源用 Result/Vod/Class/
 * Filter/Sub 拼返回 JSON,壳子不提供就 NoClassDefFoundError 被 guard 吞成空。
 * 字段名/SerializedName/构造器/静态 string() 按 FongMi CatVodSpider bean 实现,
 * Gson 序列化输出与原版一致(class/list/filters/url/header/parse/page...)。
 */
class Vod {
    @SerializedName("type_name")
    private var typeName: String? = null

    @SerializedName("vod_id")
    private var vodId: String? = null

    @SerializedName("vod_name")
    private var vodName: String? = null

    @SerializedName("vod_pic")
    private var vodPic: String? = null

    @SerializedName("vod_remarks")
    private var vodRemarks: String? = null

    @SerializedName("vod_year")
    private var vodYear: String? = null

    @SerializedName("vod_area")
    private var vodArea: String? = null

    @SerializedName("vod_actor")
    private var vodActor: String? = null

    @SerializedName("vod_director")
    private var vodDirector: String? = null

    @SerializedName("vod_content")
    private var vodContent: String? = null

    @SerializedName("vod_play_from")
    private var vodPlayFrom: String? = null

    @SerializedName("vod_play_url")
    private var vodPlayUrl: String? = null

    @SerializedName("vod_tag")
    private var vodTag: String? = null

    constructor()

    constructor(vodId: String, vodName: String, vodPic: String) {
        setVodId(vodId)
        setVodName(vodName)
        setVodPic(vodPic)
    }

    constructor(vodId: String, vodName: String, vodPic: String, vodRemarks: String) {
        setVodId(vodId)
        setVodName(vodName)
        setVodPic(vodPic)
        setVodRemarks(vodRemarks)
    }

    constructor(vodId: String, vodName: String, vodPic: String,
                vodRemarks: String, vodTag: String) {
        setVodId(vodId)
        setVodName(vodName)
        setVodPic(vodPic)
        setVodRemarks(vodRemarks)
        setVodTag(vodTag)
    }

    fun setTypeName(typeName: String?) { this.typeName = Trans.get(typeName) }
    fun getTypeName(): String? = typeName
    fun setVodId(vodId: String?) { this.vodId = vodId }
    fun getVodId(): String? = vodId
    fun setVodName(vodName: String?) { this.vodName = Trans.get(vodName) }
    fun getVodName(): String? = vodName
    fun setVodPic(vodPic: String?) { this.vodPic = vodPic }
    fun getVodPic(): String? = vodPic
    fun setVodRemarks(vodRemarks: String?) { this.vodRemarks = Trans.get(vodRemarks) }
    fun getVodRemarks(): String? = vodRemarks
    fun setVodYear(vodYear: String?) { this.vodYear = Trans.get(vodYear) }
    fun getVodYear(): String? = vodYear
    fun setVodArea(vodArea: String?) { this.vodArea = Trans.get(vodArea) }
    fun getVodArea(): String? = vodArea
    fun setVodActor(vodActor: String?) { this.vodActor = Trans.get(vodActor) }
    fun getVodActor(): String? = vodActor
    fun setVodDirector(vodDirector: String?) { this.vodDirector = Trans.get(vodDirector) }
    fun getVodDirector(): String? = vodDirector
    fun setVodContent(vodContent: String?) { this.vodContent = Trans.get(vodContent) }
    fun getVodContent(): String? = vodContent
    fun setVodPlayFrom(vodPlayFrom: String?) { this.vodPlayFrom = Trans.get(vodPlayFrom) }
    fun getVodPlayFrom(): String? = vodPlayFrom
    fun setVodPlayUrl(vodPlayUrl: String?) { this.vodPlayUrl = vodPlayUrl }
    fun getVodPlayUrl(): String? = vodPlayUrl
    fun setVodTag(vodTag: String?) { this.vodTag = vodTag }
    fun getVodTag(): String? = vodTag
}

class Class {
    @SerializedName("type_id")
    private var typeId: String? = null

    @SerializedName("type_name")
    private var typeName: String? = null

    @SerializedName("type_flag")
    private var typeFlag: String? = null

    constructor()

    constructor(typeId: String, typeName: String) {
        this.typeId = typeId
        this.typeName = Trans.get(typeName)
    }

    constructor(typeId: Int, typeName: String) : this(typeId.toString(), typeName)

    constructor(typeId: String, typeName: String, typeFlag: String) {
        this.typeId = typeId
        this.typeName = Trans.get(typeName)
        this.typeFlag = typeFlag
    }

    fun getTypeId(): String? = typeId
    fun setTypeId(typeId: String?) { this.typeId = typeId }
    fun getTypeName(): String? = typeName
    fun setTypeName(typeName: String?) { this.typeName = Trans.get(typeName) }
    fun getTypeFlag(): String? = typeFlag
    fun setTypeFlag(typeFlag: String?) { this.typeFlag = typeFlag }

    companion object {
        @JvmStatic
        fun arrayFrom(str: String): List<Class> = try {
            val type = object : TypeToken<List<Class>>() {}.type
            Gson().fromJson<List<Class>>(str, type) ?: emptyList()
        } catch (e: Throwable) { emptyList() }

        @JvmStatic
        fun objectFrom(str: String): Class? = try {
            Gson().fromJson(str, Class::class.java)
        } catch (e: Throwable) { null }
    }
}

class Filter {
    @SerializedName("key")
    private var key: String? = null

    @SerializedName("name")
    private var name: String? = null

    @SerializedName("init")
    private var init: String? = null

    @SerializedName("value")
    private var value: List<Value>? = null

    constructor()

    constructor(key: String, name: String, value: List<Value>) {
        this.key = key
        this.name = Trans.get(name)
        this.value = value
    }

    fun getKey(): String? = key
    fun setKey(key: String?) { this.key = key }
    fun getName(): String? = name
    fun setName(name: String?) { this.name = Trans.get(name) }
    fun getInit(): String? = init
    fun setInit(init: String?) { this.init = init }
    fun getValue(): List<Value>? = value
    fun setValue(value: List<Value>?) { this.value = value }

    fun trans() {
        name = Trans.get(name)
        value?.forEach { it.trans() }
    }

    class Value {
        @SerializedName("n")
        private var n: String? = null

        @SerializedName("v")
        private var v: String? = null

        constructor()

        constructor(n: String, v: String) {
            this.n = Trans.get(n)
            this.v = v
        }

        fun getN(): String? = n
        fun setN(n: String?) { this.n = Trans.get(n) }
        fun getV(): String? = v
        fun setV(v: String?) { this.v = v }

        fun trans() {
            n = Trans.get(n)
        }
    }
}

class Sub {
    @SerializedName("url")
    private var url: String? = null

    @SerializedName("name")
    private var name: String? = null

    @SerializedName("lang")
    private var lang: String? = null

    @SerializedName("format")
    private var format: String? = null

    constructor()

    constructor(url: String, name: String, lang: String) {
        this.url = url
        this.name = name
        this.lang = lang
    }

    constructor(url: String, name: String, lang: String, format: String) {
        this.url = url
        this.name = name
        this.lang = lang
        this.format = format
    }

    fun getUrl(): String? = url
    fun setUrl(url: String?) { this.url = url }
    fun getName(): String? = name
    fun setName(name: String?) { this.name = name }
    fun getLang(): String? = lang
    fun setLang(lang: String?) { this.lang = lang }
    fun getFormat(): String? = format
    fun setFormat(format: String?) { this.format = format }
}

class Result {
    @SerializedName("class")
    private var classes: List<Class>? = null

    @SerializedName("list")
    private var list: List<Vod>? = null

    @SerializedName("filters")
    private var filters: LinkedHashMap<String, List<Filter>>? = null

    @SerializedName("header")
    private var header: String? = null

    @SerializedName("url")
    private var url: String? = null

    @SerializedName("subs")
    private var subs: List<Sub>? = null

    @SerializedName("parse")
    private var parse: Int = 0

    @SerializedName("jx")
    private var jx: Int = 0

    @SerializedName("page")
    private var page: Int = 0

    @SerializedName("pagecount")
    private var pagecount: Int = 0

    @SerializedName("limit")
    private var limit: Int = 0

    @SerializedName("total")
    private var total: Int = 0

    fun classes(classes: List<Class>?): Result {
        this.classes = classes
        return this
    }

    fun vod(list: List<Vod>?): Result {
        this.list = list
        return this
    }

    fun vod(item: Vod): Result {
        this.list = listOf(item)
        return this
    }

    fun filters(filters: LinkedHashMap<String, List<Filter>>?): Result {
        this.filters = filters
        return this
    }

    fun filters(obj: JSONObject?): Result {
        if (obj == null) return this
        return try {
            val type = object : TypeToken<LinkedHashMap<String, List<Filter>>>() {}.type
            val parsed: LinkedHashMap<String, List<Filter>> =
                Gson().fromJson(obj.toString(), type)
            parsed.values.forEach { list -> list.forEach { it.trans() } }
            this.filters = parsed
            this
        } catch (e: Throwable) { this }
    }

    fun header(header: HashMap<String, String>?): Result {
        if (header.isNullOrEmpty()) return this
        this.header = Gson().toJson(header)
        return this
    }

    fun parse(): Result {
        this.parse = 1
        return this
    }

    fun parse(parse: Int): Result {
        this.parse = parse
        return this
    }

    fun jx(): Result {
        this.jx = 1
        return this
    }

    fun jx(jx: Int): Result {
        this.jx = jx
        return this
    }

    fun url(url: String?): Result {
        this.url = url
        return this
    }

    fun subs(subs: List<Sub>?): Result {
        this.subs = subs
        return this
    }

    fun page(): Result = page(1, 1, 0, 1)

    fun page(page: Int, count: Int, limit: Int, total: Int): Result {
        this.page = if (page > 0) page else Int.MAX_VALUE
        this.limit = if (limit > 0) limit else Int.MAX_VALUE
        this.total = if (total > 0) total else Int.MAX_VALUE
        this.pagecount = if (count > 0) count else Int.MAX_VALUE
        return this
    }

    fun getList(): List<Vod> = list ?: emptyList()
    fun setList(list: List<Vod>?) { this.list = list }
    fun getClasses(): List<Class>? = classes
    fun setClasses(classes: List<Class>?) { this.classes = classes }
    fun getFilters(): LinkedHashMap<String, List<Filter>>? = filters
    fun setFilters(filters: LinkedHashMap<String, List<Filter>>?) { this.filters = filters }
    fun getUrl(): String? = url
    fun setUrl(url: String?) { this.url = url }
    fun getHeader(): String? = header
    fun setHeader(header: String?) { this.header = header }
    fun getParse(): Int = parse
    fun setParse(parse: Int) { this.parse = parse }
    fun getJx(): Int = jx
    fun setJx(jx: Int) { this.jx = jx }
    fun getPage(): Int = page
    fun setPage(page: Int) { this.page = page }
    fun getPagecount(): Int = pagecount
    fun setPagecount(pagecount: Int) { this.pagecount = pagecount }
    fun getLimit(): Int = limit
    fun setLimit(limit: Int) { this.limit = limit }
    fun getTotal(): Int = total
    fun setTotal(total: Int) { this.total = total }
    fun getSubs(): List<Sub>? = subs
    fun setSubs(subs: List<Sub>?) { this.subs = subs }

    fun string(): String = toString()

    override fun toString(): String = Gson().toJson(this)

    companion object {
        @JvmStatic
        fun get(): Result = Result()

        @JvmStatic
        fun objectFrom(str: String): Result? = try {
            Gson().fromJson(str, Result::class.java)
        } catch (e: Throwable) { null }

        @JvmStatic
        fun string(classes: List<Class>, list: List<Vod>,
                   filters: LinkedHashMap<String, List<Filter>>): String =
            get().classes(classes).vod(list).filters(filters).string()

        @JvmStatic
        fun string(classes: List<Class>, list: List<Vod>, filters: JSONObject): String =
            get().classes(classes).vod(list).filters(filters).string()

        @JvmStatic
        fun string(classes: List<Class>,
                   filters: LinkedHashMap<String, List<Filter>>): String =
            get().classes(classes).filters(filters).string()

        @JvmStatic
        fun string(classes: List<Class>, filters: JSONObject): String =
            get().classes(classes).filters(filters).string()

        @JvmStatic
        fun string(classes: List<Class>, list: List<Vod>): String =
            get().classes(classes).vod(list).string()

        @JvmStatic
        fun string(list: List<Vod>): String = get().vod(list).string()

        @JvmStatic
        fun string(item: Vod): String = get().vod(item).string()
    }
}
