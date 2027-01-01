# 崽播混淆保活:jar 源靠反射调壳子提供的 CatVod 兼容层,类名/方法名不能改
-keep class com.github.catvod.** { *; }
-keep class com.zaier.shell.** { *; }
# 插件/引擎靠反射与 JNI,整包保活,只混淆其余库代码并瘦身
-keep class com.chaquo.** { *; }
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keep class com.google.mlkit.** { *; }
-keep class androidx.media3.** { *; }
-keep class tv.danmaku.ijk.** { *; }
-keep class dev.jdtech.mpv.** { *; }
-keep class app.cash.quickjs.** { *; }
-keep class com.google.gson.** { *; }
-keep class org.jsoup.** { *; }
-keep class org.apache.commons.lang3.** { *; }
-keep class com.google.zxing.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn **
-keep class androidx.recyclerview.** { *; }
