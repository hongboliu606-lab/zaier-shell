package com.zaier.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 自动测试:缓存封顶常量 + trimDir 清最旧(纯逻辑,临时目录,不用真机)。 */
class CacheTrimTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun capsAre96And248() {
        assertEquals(96L * 1024 * 1024, CacheTrim.POSTER_CAP)
        assertEquals(248L * 1024 * 1024, CacheTrim.TOTAL_CAP)
        assertEquals(64L * 1024 * 1024, CacheTrim.EXO_CAP)
        // 总封顶要装得下播放+海报两大头还有余量给其他缓存
        assertTrue(CacheTrim.TOTAL_CAP >
            CacheTrim.EXO_CAP + CacheTrim.POSTER_CAP)
    }

    private fun file(dir: File, name: String, bytes: Int, mtime: Long): File =
        File(dir, name).apply {
            writeBytes(ByteArray(bytes))
            assertTrue(setLastModified(mtime))
        }

    @Test fun trimDirDeletesOldestFirst() {
        val dir = tmp.newFolder("posters")
        val old = file(dir, "old", 400, 1_000)
        val mid = file(dir, "mid", 400, 2_000)
        val new = file(dir, "new", 400, 3_000)
        CacheTrim.trimDir(dir, 800)
        assertFalse(old.exists()) // 最旧的先删
        assertTrue(mid.exists()); assertTrue(new.exists())
        assertEquals(800, CacheTrim.dirSize(dir))
    }

    @Test fun trimDirUnderCapKeepsEverything() {
        val dir = tmp.newFolder("posters")
        file(dir, "a", 100, 1_000); file(dir, "b", 100, 2_000)
        CacheTrim.trimDir(dir, 1_000)
        assertEquals(200, CacheTrim.dirSize(dir))
    }

    @Test fun trimDirWalksSubdirsAndDirSizeSums() {
        val dir = tmp.newFolder("cache")
        val sub = File(dir, "sub").apply { mkdirs() }
        file(dir, "top", 100, 1_000)
        file(sub, "deep", 300, 2_000)
        assertEquals(400, CacheTrim.dirSize(dir))
        CacheTrim.trimDir(dir, 300)
        assertEquals(300, CacheTrim.dirSize(dir))
        assertTrue(File(sub, "deep").exists())
    }

    @Test fun trimDirNullOrMissingIsNoop() {
        CacheTrim.trimDir(null, 0)
        CacheTrim.trimDir(File(tmp.root, "不存在"), 0)
        assertEquals(0, CacheTrim.dirSize(null))
        assertEquals(0, CacheTrim.dirSize(File(tmp.root, "不存在")))
    }
}
