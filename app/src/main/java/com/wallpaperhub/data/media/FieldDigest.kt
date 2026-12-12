package com.wallpaperhub.data.media

import java.security.MessageDigest

/** Stable framing for ordered string fields. Length is in UTF-8 bytes, not characters. */
internal object FieldDigest {
    private val hex = "0123456789abcdef".toCharArray()

    fun hash(fields: Iterable<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach { uri ->
            val bytes = uri.toByteArray(Charsets.UTF_8)
            digest.update((bytes.size ushr 24).toByte())
            digest.update((bytes.size ushr 16).toByte())
            digest.update((bytes.size ushr 8).toByte())
            digest.update(bytes.size.toByte())
            digest.update(bytes)
        }
        return digest.digest().let { bytes ->
            CharArray(bytes.size * 2).also { output ->
                bytes.forEachIndexed { index, byte ->
                    val value = byte.toInt() and 0xff
                    output[index * 2] = hex[value ushr 4]
                    output[index * 2 + 1] = hex[value and 0x0f]
                }
            }.concatToString()
        }
    }
}
