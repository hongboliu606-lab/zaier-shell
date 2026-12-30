# 崽儿壳子:CatVod base.spider 桩。源里实际用到的基类方法:fetch/log/getProxyUrl。
# getProxyUrl 必须带 siteKey,壳子靠它把海报代理请求转回对应源(key 与配置登记一致)。
# 兼容 FongMi 基类:net.req/json/cached/batch/map/clearCache/getCookie/setCookie/sleep,local.get/set/delete。
# requests 已自动解压 gzip/deflate,返回头里去掉 Content-Encoding,防源二次解压报错。
# net.req 的 POST 正文有的源写 options.body(半糖直播登录),须与 data 等同;IP 直连 https 多自签证书,verify=False 与 FongMi 一致。
class _Local(object):
    """FongMi 基类 local 存储:进程内字典(域名缓存等),get/set/delete。"""
    _store = {}

    def get(self, key, default=None):
        return self._store.get(key, default)

    def set(self, key, value):
        self._store[key] = value

    def delete(self, key):
        self._store.pop(key, None)

    remove = delete


class _Net(object):
    """FongMi 基类自带的 net 工具。"""
    _cache = {}
    _cookies = {}

    def req(self, url, options=None):
        options = options or {}
        try:
            import requests
            try:
                requests.packages.urllib3.disable_warnings()
            except Exception:
                pass
            method = str(options.get("method") or "GET").upper()
            timeout = min(float(options.get("timeout") or 10000) / 1000.0, 15.0)
            headers = dict(options.get("headers") or {})
            # 没给 UA 时补浏览器 UA:python-requests UA 直连常被 WAF 404/403
            if not any(k.lower() == "user-agent" for k in headers):
                headers["User-Agent"] = ("Mozilla/5.0 (Linux; Android 13) "
                    "AppleWebKit/537.36 (KHTML, like Gecko) "
                    "Chrome/120.0 Mobile Safari/537.36")
            if not any(k.lower() == "accept-language" for k in headers):
                headers["Accept-Language"] = "zh-CN,zh;q=0.9"
            data = options.get("data")
            if data is None:
                data = options.get("body")
            kw = {}
            if str(options.get("postType") or "").lower() == "json" and data is not None:
                kw["json"] = data
            elif data is not None:
                kw["data"] = data
            cookie = self._cookies.get(self._host(url))
            if cookie and not any(k.lower() == "cookie" for k in headers):
                headers["Cookie"] = cookie
            r = requests.request(method, url, headers=headers, timeout=timeout,
                                 verify=False, **kw)
            resp_headers = {k: v for k, v in r.headers.items()
                            if k.lower() != "content-encoding"}
            return {"code": r.status_code, "content": r.content,
                    "headers": resp_headers, "url": r.url}
        except Exception as e:
            return {"error": str(e), "code": 0, "content": b"", "headers": {}}

    def _host(self, url):
        try:
            import urllib.parse
            return urllib.parse.urlsplit(str(url)).netloc
        except Exception:
            return str(url)

    def json(self, url, options=None):
        import json as _json
        resp = self.req(url, options)
        raw = resp.get("content") or b""
        if isinstance(raw, bytes):
            raw = raw.decode("utf-8", "ignore")
        try:
            return _json.loads(raw)
        except Exception:
            return {}

    def cached(self, key, options, fn):
        import time
        ttl = float((options or {}).get("ttl") or 60000) / 1000.0
        hit = self._cache.get(key)
        if hit and time.time() - hit[0] < ttl:
            return hit[1]
        value = fn()
        self._cache[key] = (time.time(), value)
        return value

    def clearCache(self, key=None):
        if key is None:
            self._cache.clear()
        else:
            self._cache.pop(key, None)

    def batch(self, items, concurrency=4):
        def one(item):
            if isinstance(item, dict):
                return self.req(item.get("url"), item.get("options"))
            return self.req(item)
        return self.map(list(items or []), lambda item, i: one(item), concurrency)

    def map(self, items, fn, concurrency=4):
        items = list(items or [])
        if not items:
            return []
        try:
            from concurrent.futures import ThreadPoolExecutor
            workers = max(1, min(int(concurrency or 4), len(items)))
            with ThreadPoolExecutor(workers) as ex:
                return list(ex.map(lambda pair: fn(pair[1], pair[0]),
                                   list(enumerate(items))))
        except Exception:
            return [fn(item, i) for i, item in enumerate(items)]

    def getCookie(self, url):
        return self._cookies.get(self._host(url), "")

    def setCookie(self, url, cookie):
        pair = str(cookie or "").split(";")[0].strip()
        if pair:
            self._cookies[self._host(url)] = pair

    def sleep(self, ms):
        import time
        time.sleep(float(ms) / 1000.0)


class Spider(object):
    _site_key = ""
    # 类属性兜底:个别源 __init__ 不调 super,照样有 net/local
    net = _Net()
    local = _Local()

    def __init__(self):
        self.net = _Net()
        self.local = _Local()

    def getProxyUrl(self):
        url = "http://127.0.0.1:9978/proxy?do=py"
        if getattr(self, "_site_key", ""):
            url += "&siteKey=" + self._site_key
        return url

    # 部分源用 self.proxyUrl(params) 方法(FongMi 基类同名):
    # 把参数拼到本地代理地址后,壳子收到后回调源的 proxy(params)/localProxy(params)
    def proxyUrl(self, params=None):
        url = self.getProxyUrl()
        if params:
            import urllib.parse
            url += "&" + urllib.parse.urlencode(params)
        return url

    def fetch(self, url, headers=None, **kw):
        # 返回带 .text/.content/.status_code/.url 的对象,兼容 requests 风格调用
        try:
            import requests
            timeout = kw.pop("timeout", 10)
            kw.setdefault("verify", False)
            hdrs = dict(headers or {})
            if not any(k.lower() == "user-agent" for k in hdrs):
                hdrs["User-Agent"] = ("Mozilla/5.0 (Linux; Android 13) "
                    "AppleWebKit/537.36 (KHTML, like Gecko) "
                    "Chrome/120.0 Mobile Safari/537.36")
            return requests.get(url, headers=hdrs, timeout=timeout, **kw)
        except Exception:
            import urllib.request
            req = urllib.request.Request(url, headers=headers or {})
            with urllib.request.urlopen(req, timeout=kw.get("timeout", 10)) as r:
                class R(object):
                    pass
                o = R()
                o.content = r.read()
                o.text = o.content.decode("utf-8", "ignore")
                o.url = r.geturl()
                o.status_code = r.status
                o.headers = dict(r.headers)
                return o

    def post(self, url, data=None, headers=None, **kw):
        import requests
        kw.setdefault("verify", False)
        hdrs = dict(headers or {})
        if not any(k.lower() == "user-agent" for k in hdrs):
            hdrs["User-Agent"] = ("Mozilla/5.0 (Linux; Android 13) "
                "AppleWebKit/537.36 (KHTML, like Gecko) "
                "Chrome/120.0 Mobile Safari/537.36")
        return requests.post(url, data=data, headers=hdrs,
                             timeout=kw.pop("timeout", 10), **kw)

    def log(self, *a):
        print("[spider]", *a)

    # 协议默认实现,源没写也不报错
    def getName(self):
        return "spider"

    def init(self, extend=""):
        pass

    def getDependence(self):
        return []

    def isVideoFormat(self, url):
        return False

    def manualVideoCheck(self):
        return False

    def destroy(self):
        pass

    def homeContent(self, filter):
        return {"class": []}

    def homeVideoContent(self):
        return {"list": []}

    def categoryContent(self, tid, pg, filter, extend):
        return {"list": []}

    def detailContent(self, ids):
        return {"list": []}

    def searchContent(self, key, quick, pg="1"):
        return {"list": []}

    def playerContent(self, flag, id, vipFlags):
        return {"parse": 0, "url": id}

    def localProxy(self, param):
        # 部分源只写 proxy(params) 不写 localProxy,转过去
        fn = getattr(self, "proxy", None)
        if callable(fn):
            return fn(param)
        return [502, "text/plain", "no proxy"]

# 2026-12-30 搜索并行+直连404重试(默认UA)
