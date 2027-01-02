package com.zaier.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 自动测试:崩溃日志格式化 + 只留最近几次(纯逻辑,临时目录)。 */
class CrashLogTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun formatContainsTimeVersionThreadAndStack() {
        val err = IllegalStateException("测试崩溃",
            RuntimeException("根源"))
        val text = CrashLog.formatCrash(
            "2027-01-02 16:00:00", "1.2.3", "main", err)
        assertTrue(text.contains("2027-01-02 16:00:00"))
        assertTrue(text.contains("版本: 1.2.3"))
        assertTrue(text.contains("线程: main"))
        assertTrue(text.contains("IllegalStateException"))
        assertTrue(text.contains("测试崩溃"))
        assertTrue(text.contains("Caused by")) // cause 链也在
        assertTrue(text.contains("CrashLogTest")) // 堆栈帧
    }

    @Test fun pruneKeepsNewestFive() {
        val dir = tmp.newFolder("crash_logs")
        for (i in 1..8) {
            File(dir, "crash_$i.txt").apply {
                writeText("log$i")
                assertTrue(setLastModified(i * 1_000L))
            }
        }
        CrashLog.prune(dir, CrashLog.MAX_KEEP)
        val left = dir.listFiles()!!.map { it.name }.sorted()
        assertEquals(
            listOf("crash_4.txt", "crash_5.txt", "crash_6.txt",
                "crash_7.txt", "crash_8.txt"), left)
    }

    @Test fun writeCrashCreatesFileAndPrunes() {
        val dir = File(tmp.root, "crash_logs")
        var last: File? = null
        for (i in 0 until CrashLog.MAX_KEEP + 2) {
            last = CrashLog.writeCrash(dir, "崩溃$i",
                1_700_000_000_000L + i * 60_000L)
            // 临时目录文件系统时间粒度粗,手动拉开修改时间保证顺序
            last.setLastModified(1_700_000_000_000L + i * 60_000L)
        }
        val files = dir.listFiles()!!.filter { it.isFile }
        assertEquals(CrashLog.MAX_KEEP, files.size)
        assertTrue(last!!.exists())
        assertEquals("崩溃${CrashLog.MAX_KEEP + 1}", last.readText())
    }
}
