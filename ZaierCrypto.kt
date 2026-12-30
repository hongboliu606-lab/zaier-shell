package com.zaier.shell

import android.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 崽播自有源加密:ZAIBO1: + Base64(IV12 + AES-256-GCM密文)。
 * 只有崽播内置密钥能解,别的壳子打开是乱码;明文接口原样兼容。
 * 密钥拆分混淆存放(防随手抄,不是绝对防破解)。
 */
object ZaierCrypto {
    private val MAGIC = "ZAIBO1:".toByteArray(Charsets.UTF_8)
    private val A = byteArrayOf(-19, 71, -22, -115, -78, -104, 79, 61, -22, 63, -80, 72, 105, -57, -94, -39)
    private val B = byteArrayOf(99, -87, 116, 35, -40, 104, 90, 77, -18, 109, -104, -88, -79, 112, -76, -5)
    private val C = byteArrayOf(-15, 96, 75, 26, 45, -82, 127, 80, -23, -13, -62, 119, -68, 63, -2, -54)
    private val D = byteArrayOf(90, 14, -68, -47, -8, -25, 80, 13, 23, 87, 9, 44, 75, -41, -43, 66)

    private fun key(): ByteArray {
        val out = ByteArray(32)
        for (i in 0 until 16) out[i] = (A[i].toInt() xor C[i].toInt()).toByte()
        for (i in 0 until 16) out[16 + i] = (B[i].toInt() xor D[i].toInt()).toByte()
        return out
    }

    fun isEncrypted(bytes: ByteArray): Boolean {
        if (bytes.size <= MAGIC.size) return false
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return false
        return true
    }

    /** 加密格式自动解密;明文原样返回。解密失败抛异常说明。 */
    fun maybeDecrypt(bytes: ByteArray): ByteArray {
        if (!isEncrypted(bytes)) return bytes
        val body = String(bytes, MAGIC.size, bytes.size - MAGIC.size,
            Charsets.UTF_8).trim()
        val raw = try { Base64.decode(body, Base64.DEFAULT) }
            catch (e: Exception) { throw Exception("崽播加密源格式损坏") }
        if (raw.size <= 12) throw Exception("崽播加密源格式损坏")
        val iv = raw.copyOfRange(0, 12)
        val cipherText = raw.copyOfRange(12, raw.size)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,
                SecretKeySpec(key(), "AES"), GCMParameterSpec(128, iv))
            cipher.doFinal(cipherText)
        } catch (e: Exception) {
            throw Exception("崽播加密源解密失败,请更新崽播到最新版")
        }
    }
}
