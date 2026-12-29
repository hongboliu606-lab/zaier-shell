# 崽儿壳子(简易版)

手搓的 TVBox 风格安卓壳子:装你现在的在线源,能看分类/列表/海报/搜索/详情/播放。
源是单文件 Python Spider(CatVod 协议),壳子用 Chaquopy 在手机里跑 Python,
播放器用官方 Media3(ExoPlayer)。默认配置:
`https://cdn.jsdelivr.net/gh/hongboliu606-lab/tvbox@main/tvbox.json`(界面上可改,会记住)。

## 怎么拿到 APK(不用装任何开发工具)

1. 在 GitHub 新建一个仓库(比如叫 `zaier-shell`,Public/Private 都行)。
2. 把本工程包解压,把里面**所有文件和文件夹**上传到仓库根目录
   (Add file → Upload files,全选拖进去)。
   - 注意:`.github` 文件夹在有些文件管理器里是隐藏的,别漏传;
     如果网页上传漏了它,就在仓库里点 Add file → Create new file,
     文件名填 `.github/workflows/build.yml`,把工程里那个文件的内容粘贴进去提交。
3. 上传后 GitHub 会自动编译:进仓库的 **Actions** 页,等 "Build APK" 跑完(几分钟)。
4. 点进那次运行,底部 **Artifacts** 里下载 `zaier-shell-apk`,解压就是 APK。
5. APK 传到手机安装(允许"安装未知应用")。以后改代码再 push,Actions 会自动出新包。

## 用法

- 打开 App 自动加载配置,点站名进站;分类横排点选,底部按钮加载下一页,顶部可搜索。
- 点海报进详情,选线路/集数播放(横屏)。
- 换配置:首页顶部改地址,点「加载」。

## 已知限制(简易版,先说清楚)

- **parse=1 嗅探不支持**:源抓不到直链、要壳子嗅探的集会提示不支持,播不了。
- **只支持 py 源**:JS 源、jar 源的站会提示不支持。
- 海报走本地代理(127.0.0.1:9978),个别源海报慢属正常;源本身失效/被墙壳子救不了。
- 没有收藏/历史/倍速/画质切换,界面是原生控件的朴素版。
- 依赖:pip 装了 requests + pycryptodome;源里用了别的第三方库会报错,告诉崽儿再加。

## 工程结构

- `app/src/main/java/com/zaier/shell/` Kotlin 代码(首页/站点/详情/播放/代理/海报)
- `app/src/main/python/runner.py` Python 桥(加载源、调方法、转 JSON)
- `app/src/main/python/base/spider.py` CatVod 基类桩(fetch/log/getProxyUrl)
- `.github/workflows/build.yml` 自动编译出 APK

版本:Chaquopy 17.2.0(Python 3.11)、Media3 1.11.2、AGP 8.7.3、Kotlin 2.0.21、Gradle 8.9。
