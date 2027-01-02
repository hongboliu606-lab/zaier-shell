package com.zaier.shell

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 备份可选密码:PBKDF2-HmacSHA256 派生密钥 + AES-256-GCM 加密。
 * 格式三行:标记 / 迭代次数 / Base64(盐16 + IV12 + 密文)。
 * 纯函数不依赖安卓 API,单元测试能直接跑;Base64 自己编解码,
 * 低版本安卓(java.util.Base64 要 API26)也能用。
 */
object BackupCrypto {
    const val MARKER = "ZAIBO-BACKUP-ENCRYPTED-V1"
    const val ITERATIONS = 120000
    private const val MAX_ITERATIONS = 1000000
    private const val SALT_LEN = 16
    private const val IV_LEN = 12

    fun isEncrypted(text: String): Boolean =
        text.trimStart().startsWith(MARKER)

    fun encrypt(plain: String, password: String): String {
        require(password.isNotEmpty()) { "密码不能为空" }
        val rnd = SecureRandom()
        val salt = ByteArray(SALT_LEN).also { rnd.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { rnd.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt, ITERATIONS),
            GCMParameterSpec(128, iv))
        val body = salt + iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return MARKER + "\n" + ITERATIONS + "\n" + b64Encode(body)
    }

    fun decrypt(text: String, password: String): String {
        require(password.isNotEmpty()) { "密码不能为空" }
        val lines = text.trim().lines()
        require(lines.size >= 3 && lines[0].trim() == MARKER) { "备份格式不对" }
        val iterations = lines[1].trim().toIntOrNull()
            ?: throw IllegalArgumentException("备份格式不对")
        require(iterations in 1..MAX_ITERATIONS) { "备份迭代次数超限" }
        val body = b64Decode(lines.drop(2).joinToString("").trim())
        require(body.size > SALT_LEN + IV_LEN) { "备份格式不对" }
        val salt = body.copyOfRange(0, SALT_LEN)
        val iv = body.copyOfRange(SALT_LEN, SALT_LEN + IV_LEN)
        val data = body.copyOfRange(SALT_LEN + IV_LEN, body.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(password, salt, iterations),
            GCMParameterSpec(128, iv))
        // 密码错/密文被改:GCM 校验抛 AEADBadTagException,上层提示密码不对
        return String(cipher.doFinal(data), Charsets.UTF_8)
    }

    private fun key(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    private val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private fun b64Encode(data: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            sb.append(B64[b0 shr 2])
            sb.append(B64[((b0 and 3) shl 4) or (b1 shr 4)])
            sb.append(if (i + 1 < data.size) B64[((b1 and 15) shl 2) or (b2 shr 6)] else '=')
            sb.append(if (i + 2 < data.size) B64[b2 and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    private fun b64Decode(s: String): ByteArray {
        val clean = s.filter { !it.isWhitespace() }
        require(clean.length % 4 == 0) { "备份格式不对" }
        val out = mutableListOf<Byte>()
        var i = 0
        while (i < clean.length) {
            val v = IntArray(4)
            var pad = 0
            for (j in 0..3) {
                val c = clean[i + j]
                if (c == '=') { pad++; v[j] = 0 }
                else {
                    val idx = B64.indexOf(c)
                    require(idx >= 0) { "备份格式不对" }
                    v[j] = idx
                }
            }
            out.add(((v[0] shl 2) or (v[1] shr 4)).toByte())
            if (pad < 2) out.add((((v[1] and 15) shl 4) or (v[2] shr 2)).toByte())
            if (pad < 1) out.add((((v[2] and 3) shl 6) or v[3]).toByte())
            i += 4
        }
        return ByteArray(out.size) { out[it] }
    }
}
