package me.zhanghai.android.files.provider.sftp.client

import com.hierynomus.sshj.transport.cipher.GcmCipher
import net.schmizz.sshj.common.Factory
import net.schmizz.sshj.transport.cipher.Cipher
import java.security.GeneralSecurityException
import javax.crypto.Cipher as JavaCipher

/**
 * AES-GCM ciphers that use the platform's crypto provider instead of BouncyCastle.
 *
 * sshj takes its ciphers from BouncyCastle once it's registered (which we have to do, see
 * [SecurityProviderHelper]), and BouncyCastle's AES and ChaCha20 are pure Java. The platform
 * provider (Conscrypt on Android) uses the CPU's AES instructions, which is many times faster and
 * makes encryption no longer the bottleneck of fast transfers.
 */
object PlatformGcmCiphers {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12
    private const val AUTHENTICATION_TAG_SIZE = 16

    val factories: List<Factory.Named<Cipher>> = listOf(
        GcmFactory("aes128-gcm@openssh.com", 16), GcmFactory("aes256-gcm@openssh.com", 32)
    )

    private class GcmFactory(
        private val name: String,
        private val keySize: Int
    ) : Factory.Named<Cipher> {
        override fun create(): Cipher = PlatformGcmCipher(keySize)

        override fun getName(): String = name

        override fun toString(): String = name
    }

    private class PlatformGcmCipher(
        private val keySize: Int
    ) : GcmCipher(IV_SIZE, AUTHENTICATION_TAG_SIZE, keySize, "AES", TRANSFORMATION) {
        override fun init(mode: Cipher.Mode, key: ByteArray, iv: ByteArray) {
            val platformCipher = try {
                JavaCipher.getInstance(TRANSFORMATION)
            } catch (e: GeneralSecurityException) {
                e.printStackTrace()
                // Fall back to BouncyCastle.
                super.init(mode, key, iv)
                return
            }
            // @see net.schmizz.sshj.transport.cipher.BaseCipher.resize
            val resizedKey = if (key.size > keySize) key.copyOf(keySize) else key
            val resizedIv = if (iv.size > IV_SIZE) iv.copyOf(IV_SIZE) else iv
            try {
                cipher = platformCipher
                initCipher(platformCipher, mode, resizedKey, resizedIv)
            } catch (e: GeneralSecurityException) {
                e.printStackTrace()
                super.init(mode, key, iv)
            }
        }
    }
}
