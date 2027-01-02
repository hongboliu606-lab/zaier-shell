package com.zaier.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 自动测试:备份可选密码(PBKDF2+AES-GCM 纯函数,不用真机)。 */
class BackupCryptoTest {
    private val plain = """{"app":"zaier-shell","zaier":{"config_url":"https://例.example/x.json"}}"""

    @Test fun roundTrip() {
        val enc = BackupCrypto.encrypt(plain, "爸爸的密码123")
        assertTrue(BackupCrypto.isEncrypted(enc))
        assertTrue(enc.startsWith(BackupCrypto.MARKER))
        assertFalse(enc.contains("config_url")) // 密文里看不到明文
        assertEquals(plain, BackupCrypto.decrypt(enc, "爸爸的密码123"))
    }

    @Test fun plainBackupNotMarkedEncrypted() {
        assertFalse(BackupCrypto.isEncrypted(plain))
        assertFalse(BackupCrypto.isEncrypted("  \n$plain"))
    }

    @Test fun wrongPasswordThrows() {
        val enc = BackupCrypto.encrypt(plain, "对的密码")
        try {
            BackupCrypto.decrypt(enc, "错的密码")
            fail("错密码应该抛异常")
        } catch (e: javax.crypto.AEADBadTagException) {
            // 预期:GCM 校验不过,设置页据此提示「密码不对」
        }
    }

    @Test fun tamperedCiphertextThrows() {
        val enc = BackupCrypto.encrypt(plain, "pw")
        val lines = enc.trim().lines().toMutableList()
        val body = lines[2].toCharArray()
        body[40] = if (body[40] == 'A') 'B' else 'A' // 改密文一个字符
        lines[2] = String(body)
        try {
            BackupCrypto.decrypt(lines.joinToString("\n"), "pw")
            fail("改过的密文应该抛异常")
        } catch (e: Exception) {
            assertTrue(e is javax.crypto.AEADBadTagException ||
                e is IllegalArgumentException)
        }
    }

    @Test fun samePasswordDifferentSaltDifferentCiphertext() {
        val a = BackupCrypto.encrypt(plain, "pw")
        val b = BackupCrypto.encrypt(plain, "pw")
        assertNotEquals(a, b) // 随机盐+IV,两次导出不一样
        assertEquals(plain, BackupCrypto.decrypt(a, "pw"))
        assertEquals(plain, BackupCrypto.decrypt(b, "pw"))
    }

    @Test fun emptyPasswordAndMalformedRejected() {
        try {
            BackupCrypto.encrypt(plain, "")
            fail("空密码应该抛异常")
        } catch (e: IllegalArgumentException) { }
        try {
            BackupCrypto.decrypt(BackupCrypto.MARKER + "\n120000\n!!!不是base64!!!", "pw")
            fail("坏格式应该抛异常")
        } catch (e: IllegalArgumentException) { }
        try {
            // 迭代次数被改成天文数字:直接拒,不让导入卡死
            val enc = BackupCrypto.encrypt(plain, "pw")
                .replaceFirst(BackupCrypto.ITERATIONS.toString(), "999999999")
            BackupCrypto.decrypt(enc, "pw")
            fail("迭代次数超限应该抛异常")
        } catch (e: IllegalArgumentException) { }
    }
}
