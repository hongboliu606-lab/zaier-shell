# 崽儿壳子:CatVod base.spider 桩。源里实际用到的基类方法:fetch/log/getProxyUrl。
# getProxyUrl 必须带 siteKey,壳子靠它把海报代理请求转回对应源(key 与配置登记一致)。
class _Net(object):
    """FongMi 基类自带的 net 工具:net.req(url, options)->dict, net.sleep(ms)。"""
    def req(self, url, options=None):
        options = options or {}
        try:
            import requests
            method = str(options.get("method") or "GET").upper()
            timeout = float(options.get("timeout") or 10000) / 1000.0
            r = requests.request(method, url, headers=options.get("headers") or {},
                                 data=options.get("data"), timeout=timeout)
            return {"code": r.status_code, "content": r.content,
                    "headers": dict(r.headers), "url": r.url}
        except Exception as e:
            return {"error": str(e), "code": 0, "content": b"", "headers": {}}

    def sleep(self, ms):
        import time
        time.sleep(float(ms) / 1000.0)


class Spider(object):
    _site_key = ""

    def __init__(self):
        self.net = _Net()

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
            return requests.get(url, headers=headers or {}, timeout=timeout, **kw)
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
        return requests.post(url, data=data, headers=headers or {},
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
