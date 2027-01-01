package com.zaier.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自动测试第一批:去广告清单过滤(纯逻辑,不用真机)。 */
class AdFilterTest {
    private fun playlist(adHost: String): String {
        val sb = StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:10\n")
        // 正片 20 段 x10 秒
        for (i in 1..20) sb.append("#EXTINF:10,\nhttps://main.example.com/v$i.ts\n")
        sb.append("#EXT-X-DISCONTINUITY\n")
        // 插入段 2 段 x10 秒,异域名
        for (i in 1..2) sb.append("#EXTINF:10,\nhttps://$adHost/ad$i.ts\n")
        sb.append("#EXT-X-DISCONTINUITY\n")
        for (i in 21..30) sb.append("#EXTINF:10,\nhttps://main.example.com/v$i.ts\n")
        sb.append("#EXT-X-ENDLIST\n")
        return sb.toString()
    }

    @Test fun foreignShortInsertRemoved() {
        val (out, removed) = AdFilter.filterPlaylist(
            playlist("ads.example.net"), "https://main.example.com/index.m3u8")
        assertEquals(20.0, removed, 0.01)
        assertTrue(!out.contains("ads.example.net"))
        assertTrue(out.contains("v30.ts"))
    }

    @Test fun sameHostInsertKept() {
        val (out, removed) = AdFilter.filterPlaylist(
            playlist("main.example.com"), "https://main.example.com/index.m3u8")
        assertEquals(0.0, removed, 0.01)
        assertTrue(out.contains("ad1.ts"))
    }

    @Test fun tinyPlaylistUntouched() {
        val text = "#EXTM3U\n#EXTINF:10,\na.ts\n#EXT-X-ENDLIST\n"
        val (out, removed) = AdFilter.filterPlaylist(text, "https://x.example.com/i.m3u8")
        assertEquals(text, out); assertEquals(0.0, removed, 0.01)
    }
}
