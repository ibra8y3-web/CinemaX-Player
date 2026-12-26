package com.example.security

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class VaultCryptoManager(private val context: Context) {

    private val vaultDir = File(context.filesDir, "secure_vault").apply {
        if (!exists()) mkdirs()
    }

    private val tempPlayDir = File(context.cacheDir, "vault_playback").apply {
        if (!exists()) mkdirs()
    }

    companion object {
        private const val CIPHER = "AES/CBC/PKCS5Padding"
        private const val LEGACY_SALT = "NovaVault_Security_Salt_2026_x#"
        private val MAGIC = "CXV2".toByteArray(Charsets.US_ASCII)
        private const val SALT_SIZE = 16
        private const val IV_SIZE = 16
        private const val MAC_SIZE = 32
        private const val FILE_ITERATIONS = 200_000
        private const val PIN_ITERATIONS = 100_000

        /** PBKDF2-HMAC-SHA1 is available on every Android version the app supports. */
        private fun pbkdf2(pin: String, salt: ByteArray, iterations: Int, bytes: Int): ByteArray =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                .generateSecret(PBEKeySpec(pin.toCharArray(), salt, iterations, bytes * 8))
                .encoded

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

        private fun legacyDigest(pin: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest((pin + LEGACY_SALT).toByteArray(Charsets.UTF_8))

        /** "v2:salt:hash" with a random salt. Slow on purpose: call off the main thread. */
        fun hashPin(pin: String): String {
            val salt = ByteArray(SALT_SIZE).also { SecureRandom().nextBytes(it) }
            return "v2:${salt.toHex()}:${pbkdf2(pin, salt, PIN_ITERATIONS, 32).toHex()}"
        }

        /** Also accepts hashes saved by older versions. */
        fun verifyPin(enteredPin: String, storedHash: String?): Boolean {
            if (storedHash == null) return false
            if (!storedHash.startsWith("v2:")) return legacyDigest(enteredPin).toHex() == storedHash
            val parts = storedHash.split(":")
            if (parts.size != 3) return false
            val salt = parts[1].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            return pbkdf2(enteredPin, salt, PIN_ITERATIONS, 32).toHex() == parts[2]
        }
    }

    /** Keeps file names (which may come from an imported backup) inside the vault folder. */
    private fun vaultFile(name: String) = File(vaultDir, File(name).name)

    private fun keys(pin: String, salt: ByteArray): Pair<SecretKeySpec, SecretKeySpec> {
        val bytes = pbkdf2(pin, salt, FILE_ITERATIONS, 64)
        return SecretKeySpec(bytes.copyOfRange(0, 32), "AES") to
            SecretKeySpec(bytes.copyOfRange(32, 64), "HmacSHA256")
    }

    /**
     * Layout: "CXV2" | salt | iv | ciphertext | HMAC of everything before it.
     * The result is decrypted again and compared with the source before returning,
     * because the caller deletes the original afterwards.
     */
    suspend fun encryptVideo(
        sourceUri: Uri,
        pin: String,
        outputFileName: String
    ): File = withContext(Dispatchers.IO) {
        val random = SecureRandom()
        val salt = ByteArray(SALT_SIZE).also { random.nextBytes(it) }
        val iv = ByteArray(IV_SIZE).also { random.nextBytes(it) }
        val (encKey, macKey) = keys(pin, salt)
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, encKey, IvParameterSpec(iv)) }
        val mac = Mac.getInstance("HmacSHA256").apply { init(macKey) }
        val sourceDigest = MessageDigest.getInstance("SHA-256")
        val encryptedFile = vaultFile(outputFileName)
        var total = 0L

        try {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(encryptedFile).use { out ->
                    fun emit(data: ByteArray?) {
                        if (data != null) {
                            mac.update(data)
                            out.write(data)
                        }
                    }
                    emit(MAGIC)
                    emit(salt)
                    emit(iv)
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        total += read
                        sourceDigest.update(buffer, 0, read)
                        emit(cipher.update(buffer, 0, read))
                    }
                    emit(cipher.doFinal())
                    out.write(mac.doFinal())
                    out.fd.sync()
                }
            } ?: throw IllegalStateException("Cannot open input stream for $sourceUri")

            check(total > 0L) { "الملف الأصلي فارغ" }
            val restored = MessageDigest.getInstance("SHA-256")
            decryptV2(encryptedFile, pin) { data -> restored.update(data) }
            check(MessageDigest.isEqual(sourceDigest.digest(), restored.digest())) {
                "فشل التحقق من النسخة المشفرة"
            }
            encryptedFile
        } catch (e: Exception) {
            encryptedFile.delete()
            throw e
        }
    }

    /** Verifies the HMAC first, so a wrong PIN or a damaged file is rejected up front. */
    private fun decryptV2(file: File, pin: String, sink: (ByteArray) -> Unit) {
        RandomAccessFile(file, "r").use { raf ->
            val headerSize = MAGIC.size + SALT_SIZE + IV_SIZE
            val macStart = raf.length() - MAC_SIZE
            check(macStart > headerSize) { "الملف المشفر تالف" }

            val header = ByteArray(headerSize)
            raf.readFully(header)
            val salt = header.copyOfRange(MAGIC.size, MAGIC.size + SALT_SIZE)
            val iv = header.copyOfRange(MAGIC.size + SALT_SIZE, headerSize)
            val (encKey, macKey) = keys(pin, salt)

            val buffer = ByteArray(64 * 1024)
            fun forEachChunk(action: (Int) -> Unit) {
                raf.seek(headerSize.toLong())
                var remaining = macStart - headerSize
                while (remaining > 0) {
                    val size = minOf(remaining, buffer.size.toLong()).toInt()
                    raf.readFully(buffer, 0, size)
                    action(size)
                    remaining -= size
                }
            }

            val mac = Mac.getInstance("HmacSHA256").apply { init(macKey) }
            mac.update(header)
            forEachChunk { mac.update(buffer, 0, it) }
            val expected = ByteArray(MAC_SIZE)
            raf.seek(macStart)
            raf.readFully(expected)
            check(MessageDigest.isEqual(mac.doFinal(), expected)) { "رمز غير صحيح أو ملف تالف" }

            val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, encKey, IvParameterSpec(iv)) }
            forEachChunk { size -> cipher.update(buffer, 0, size)?.let(sink) }
            sink(cipher.doFinal())
        }
    }

    /** Files written by older versions: iv | ciphertext, key = SHA-256(pin + fixed salt). */
    private fun decryptLegacy(file: File, pin: String, sink: (ByteArray) -> Unit) {
        FileInputStream(file).use { input ->
            val iv = ByteArray(IV_SIZE)
            check(input.read(iv) == IV_SIZE) { "الملف المشفر تالف" }
            val cipher = Cipher.getInstance(CIPHER).apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(legacyDigest(pin), "AES"), IvParameterSpec(iv))
            }
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                cipher.update(buffer, 0, read)?.let(sink)
            }
            sink(cipher.doFinal())
        }
    }

    suspend fun decryptToTempForPlayback(
        encryptedFileName: String,
        pin: String
    ): File = withContext(Dispatchers.IO) {
        val encryptedFile = vaultFile(encryptedFileName)
        if (!encryptedFile.exists()) {
            throw IllegalArgumentException("الملف المشفر غير موجود")
        }
        val isV2 = FileInputStream(encryptedFile).use { input ->
            val head = ByteArray(MAGIC.size)
            input.read(head) == MAGIC.size && head.contentEquals(MAGIC)
        }
        val tempFile = File(tempPlayDir.apply { mkdirs() }, "temp_play_${System.currentTimeMillis()}.mp4")
        try {
            FileOutputStream(tempFile).use { out ->
                val sink: (ByteArray) -> Unit = { data -> out.write(data) }
                if (isV2) decryptV2(encryptedFile, pin, sink) else decryptLegacy(encryptedFile, pin, sink)
            }
            tempFile
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
    }

    fun cleanTempFiles() {
        try {
            tempPlayDir.listFiles()?.forEach { it.delete() }
        } catch (_: Exception) {}
    }

    fun deleteEncryptedFile(fileName: String): Boolean {
        return try {
            vaultFile(fileName).delete()
        } catch (_: Exception) {
            false
        }
    }
}
