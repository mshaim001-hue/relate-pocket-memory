package dev.underdot.pocketmemory.relay

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM payload the phone uploads. The relay stores these bytes and never
 * decrypts them. [FORMAT] must match SNAPSHOT_FORMAT in the Worker.
 *
 * Layout: ASCII "PM01", 12-byte IV, then the GCM ciphertext and tag.
 * A software key supplies the IV here. An Android Keystore key is not
 * exportable and generates the IV itself; that IV is still written into the payload.
 */
object SnapshotCipher {
    const val FORMAT: String = "aes-gcm-v1"

    private val magic = byteArrayOf('P'.code.toByte(), 'M'.code.toByte(), '0'.code.toByte(), '1'.code.toByte())
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    fun encrypt(plaintext: ByteArray, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = if (key.format == null) {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.iv
        } else {
            ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }.also { generated ->
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, generated))
            }
        }
        val body = cipher.doFinal(plaintext)
        return magic + iv + body
    }

    fun decrypt(payload: ByteArray, key: SecretKey): ByteArray {
        if (payload.size < magic.size + IV_LEN + TAG_BITS / 8) {
            throw GeneralSecurityException("snapshot payload is too short")
        }
        if (!payload.copyOfRange(0, magic.size).contentEquals(magic)) {
            throw GeneralSecurityException("snapshot payload has the wrong header")
        }
        val iv = payload.copyOfRange(magic.size, magic.size + IV_LEN)
        val body = payload.copyOfRange(magic.size + IV_LEN, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(body)
    }
}
