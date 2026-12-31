# 崽儿壳子 Python 桥:加载单文件 Spider、串行调用、结果转 JSON 给 Kotlin。
import base64
import importlib.util
import os
import json
import sys
import threading
import traceback

_spiders = {}
_load_lock = threading.Lock()
_key_locks = {}
_key_locks_guard = threading.Lock()


def _lock_for(key):
    with _key_locks_guard:
        lock = _key_locks.get(key)
        if lock is None:
            lock = threading.Lock()
            _key_locks[key] = lock
        return lock


def _jsonable(obj):
    if obj is None or isinstance(obj, (str, int, float, bool)):
        return obj
    if isinstance(obj, dict):
        return {str(k): _jsonable(v) for k, v in obj.items()}
    if isinstance(obj, (list, tuple)):
        return [_jsonable(v) for v in obj]
    if isinstance(obj, bytes):
        return obj.decode("utf-8", "ignore")
    return str(obj)


def load(key, path, extend=""):
    with _load_lock:
        return _load_locked(key, path, extend)


def _load_locked(key, path, extend=""):
    """按文件路径动态加载 Spider 并实例化;同 key 重复加载直接复用。"""
    if key in _spiders:
        return json.dumps({"ok": True, "name": _safe_name(_spiders[key])})
    mod_name = "zaier_spider_" + "".join(c if c.isalnum() else "_" for c in key)
    spec = importlib.util.spec_from_file_location(mod_name, path)
    mod = importlib.util.module_from_spec(spec)
    sys.modules[mod_name] = mod
    spec.loader.exec_module(mod)
    spider = mod.Spider()
    spider._site_key = key
    try:
        spider.init(extend or "")
    except TypeError:
        spider.init()
    _spiders[key] = spider
    return json.dumps({"ok": True, "name": _safe_name(spider)})


def _safe_name(spider):
    try:
        return str(spider.getName())
    except Exception:
        return ""


def call(key, method, args_json):
    """args_json 是 JSON 数组;返回 JSON 字符串 {ok,result} 或 {ok:false,error}。"""
    try:
        spider = _spiders.get(key)
        if spider is None:
            return json.dumps({"ok": False, "error": "源未加载: " + key})
        args = json.loads(args_json or "[]")
        fn = getattr(spider, method)
        result = fn(*args)
        return json.dumps({"ok": True, "result": _jsonable(result)}, ensure_ascii=False)
    except Exception:
        lines = [ln.strip() for ln in traceback.format_exc(limit=3).splitlines() if ln.strip()]
        msg = lines[-1] if lines else "调用失败"
        return json.dumps({"ok": False, "error": msg}, ensure_ascii=False)


def proxy(key, params_json):
    """调 localProxy,返回 JSON {status,ctype,body_b64};兼容三元组/字典/字符串返回。"""
    try:
        spider = _spiders.get(key)
        if spider is None:
            return json.dumps({"status": 502, "ctype": "text/plain",
                               "body_b64": base64.b64encode(b"spider not loaded").decode()})
        params = json.loads(params_json or "{}")
        ret = spider.localProxy(params)
        status, ctype, body = 200, "application/octet-stream", b""
        if isinstance(ret, (list, tuple)) and len(ret) >= 3:
            status, ctype, body = int(ret[0]), str(ret[1]), ret[2]
        elif isinstance(ret, dict):
            status = int(ret.get("code") or ret.get("status") or 200)
            ctype = str(ret.get("content-type") or ret.get("ctype") or ctype)
            body = ret.get("content") or ret.get("body") or b""
        elif ret is not None:
            body = ret
        if isinstance(body, str):
            body = body.encode("utf-8")
        elif isinstance(body, bytearray):
            body = bytes(body)
        elif not isinstance(body, bytes):
            body = str(body).encode("utf-8")
        return json.dumps({"status": status, "ctype": ctype,
                           "body_b64": base64.b64encode(body).decode()})
    except Exception:
        err = traceback.format_exc(limit=3).encode("utf-8", "ignore")
        return json.dumps({"status": 502, "ctype": "text/plain",
                           "body_b64": base64.b64encode(err).decode()})


def set_proxy(url=""):
    """壳子单独代理:写环境变量,py 源的 requests(trust_env)自动走代理。
    url 为空清掉;本机地址(本地代理服务 9978)永远直连。"""
    for k in ("http_proxy", "https_proxy", "all_proxy",
              "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY"):
        if url:
            os.environ[k] = url
        else:
            os.environ.pop(k, None)
    os.environ["no_proxy"] = "127.0.0.1,localhost"
    os.environ["NO_PROXY"] = "127.0.0.1,localhost"
    return "ok"
