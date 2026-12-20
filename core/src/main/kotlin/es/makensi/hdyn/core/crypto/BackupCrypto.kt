package es.makensi.hdyn.core.crypto

import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class WrongPassphraseException : Exception("wrong passphrase or damaged backup")
class NotABackupException(msg: String) : Exception(msg)

/**
 * The backup container: `HDYN` · format byte · salt(16) · iv(12) · AES-256-GCM(ciphertext+tag).
 * Key = PBKDF2-HMAC-SHA256(passphrase NFC, salt, 600 000). The header is the AAD, so a
 * changed format byte fails like a wrong passphrase. A fresh salt and IV every time: one
 * file never reveals that two backups hold the same data.
 */
object BackupCrypto {
    private val MAGIC = "HDYN".toByteArray(Charsets.US_ASCII)
    const val FORMAT: Byte = 1
    const val ITERATIONS = 600_000
    private const val SALT = 16
    private const val IV = 12
    private val random = SecureRandom()

    fun seal(plain: ByteArray, passphrase: String, iterations: Int = ITERATIONS): ByteArray {
        val salt = ByteArray(SALT).also(random::nextBytes)
        val iv = ByteArray(IV).also(random::nextBytes)
        val header = MAGIC + FORMAT
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(passphrase, salt, iterations), GCMParameterSpec(128, iv))
        c.updateAAD(header)
        return header + salt + iv + c.doFinal(plain)
    }

    fun open(sealed: ByteArray, passphrase: String, iterations: Int = ITERATIONS): ByteArray {
        if (!isBackup(sealed)) throw NotABackupException("not an HDYN backup")
        if (sealed[4] != FORMAT) throw NotABackupException("backup format ${sealed[4]} is not supported")
        if (sealed.size < 5 + SALT + IV + 16) throw NotABackupException("backup is truncated")
        val salt = sealed.copyOfRange(5, 5 + SALT)
        val iv = sealed.copyOfRange(5 + SALT, 5 + SALT + IV)
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(passphrase, salt, iterations), GCMParameterSpec(128, iv))
            c.updateAAD(sealed.copyOfRange(0, 5))
            c.doFinal(sealed, 5 + SALT + IV, sealed.size - 5 - SALT - IV)
        } catch (e: javax.crypto.AEADBadTagException) {
            throw WrongPassphraseException()
        }
    }

    fun isBackup(b: ByteArray): Boolean = b.size > 5 && b.copyOfRange(0, 4).contentEquals(MAGIC)

    private fun key(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val chars = Normalizer.normalize(passphrase, Normalizer.Form.NFC).toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, 256)
        try {
            return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword(); chars.fill('\u0000')
        }
    }
}
