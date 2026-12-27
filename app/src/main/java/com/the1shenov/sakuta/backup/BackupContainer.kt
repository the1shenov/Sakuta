package com.the1shenov.sakuta.backup

import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

enum class BackupErrorCode {
    EMPTY_PASSWORD,
    INVALID_FORMAT,
    UNSUPPORTED_VERSION,
    WRONG_PASSWORD_OR_CORRUPTED,
    LIMIT_EXCEEDED,
    INSUFFICIENT_SPACE,
}

class BackupException(
    val code: BackupErrorCode,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

data class BackupLimits(
    val maxPayloadBytes: Long = 32L * 1024 * 1024, // 32 MiB exact limit
    val chunkSizeBytes: Int = 64 * 1024,           // 64 KiB streaming chunk
    // S1 baseline: 210,000 PBKDF2-HMAC-SHA256 iterations; can be raised (e.g. 600,000) after
    // Redmi latency profiling while remaining header-compatible with existing containers.
    val kdfIterations: Int = 210_000,
    val minAcceptedIterations: Int = 100_000,
    val maxAcceptedIterations: Int = 2_000_000,
    val freeSpaceSafetyMarginBytes: Long = 1024L * 1024L, // 1 MiB margin
) {
    fun validateForEncrypt() {
        if (maxPayloadBytes <= 0L) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Недопустимый maxPayloadBytes: $maxPayloadBytes")
        }
        if (chunkSizeBytes < 4 * 1024 || chunkSizeBytes > 1024 * 1024) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Недопустимый размер блока контейнера: $chunkSizeBytes")
        }
        if (kdfIterations < minAcceptedIterations || kdfIterations > maxAcceptedIterations) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Недопустимое число итераций KDF: $kdfIterations")
        }
    }
}

fun interface FreeSpaceProvider {
    fun usableSpaceBytes(directory: File): Long
}

/**
 * Portable password-encrypted streaming backup container (magic "SKTB", version 1).
 *
 * Cryptography (standard JCA / Android Conscrypt, no Android Keystore dependency):
 * - KDF: PBKDF2WithHmacSHA256 (16-byte random salt, 256-bit key)
 * - AEAD: chunked AES-256-GCM (128-bit auth tag, 64 KiB chunks)
 * - Per-chunk 96-bit nonce = baseNonce[0..7] || (baseNonce[8..11] XOR chunkIndex)
 * - Per-chunk AAD = full 52-byte header || chunkIndex (4B) || isFinal (1B)
 *
 * Streams in O(1) memory (~128 KiB buffers) even for 32 MiB payloads.
 * IMPORTANT: Because [decrypt] streams authenticated chunks as they are verified, callers MUST
 * pass an isolated temporary sink (temp file or buffer) and commit to live storage only after
 * [decrypt] returns normally (EOF + final tag verified).
 */
object BackupContainer {
    private val MAGIC = byteArrayOf('S'.code.toByte(), 'K'.code.toByte(), 'T'.code.toByte(), 'B'.code.toByte())
    const val CURRENT_VERSION: Short = 1
    private const val KDF_PBKDF2_HMAC_SHA256: Byte = 1
    private const val CIPHER_AES_256_GCM: Byte = 1
    private const val SALT_LEN = 16
    private const val NONCE_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
    const val HEADER_BYTES = 4 + 2 + 1 + 1 + 4 + SALT_LEN + NONCE_LEN + 4 + 8 // 52 bytes

    private val defaultFreeSpaceProvider = FreeSpaceProvider { dir -> dir.usableSpace }

    fun encrypt(
        plaintext: InputStream,
        plaintextLength: Long,
        output: OutputStream,
        password: CharArray,
        limits: BackupLimits = BackupLimits(),
        random: SecureRandom = SecureRandom(),
    ) {
        if (password.isEmpty()) {
            throw BackupException(BackupErrorCode.EMPTY_PASSWORD, "Пароль не может быть пустым")
        }
        limits.validateForEncrypt()
        if (plaintextLength < 0L || plaintextLength > limits.maxPayloadBytes) {
            throw BackupException(
                BackupErrorCode.LIMIT_EXCEEDED,
                "Размер копии ($plaintextLength байт) превышает лимит (${limits.maxPayloadBytes} байт)",
            )
        }

        val salt = ByteArray(SALT_LEN).also(random::nextBytes)
        val baseNonce = ByteArray(NONCE_LEN).also(random::nextBytes)
        val header = encodeHeader(
            version = CURRENT_VERSION,
            iterations = limits.kdfIterations,
            salt = salt,
            baseNonce = baseNonce,
            chunkSize = limits.chunkSizeBytes,
            plaintextLength = plaintextLength,
        )

        val keyBytes = deriveKey(password, salt, limits.kdfIterations)
        val keySpec = SecretKeySpec(keyBytes, "AES")
        try {
            output.write(header)

            val chunkSize = limits.chunkSizeBytes
            val inBuf = ByteArray(chunkSize)
            var remaining = plaintextLength
            var chunkIndex = 0

            // Handle 0-byte payload as a single empty final chunk so EOF is always authenticated.
            if (plaintextLength == 0L) {
                val cipherText = encryptChunk(keySpec, baseNonce, header, chunkIndex, isFinal = true, inBuf, 0)
                output.write(cipherText)
                ensureNoExtraBytes(plaintext)
                output.flush()
                return
            }

            while (remaining > 0L) {
                val toRead = minOf(remaining, chunkSize.toLong()).toInt()
                val read = readFullyOrEof(plaintext, inBuf, toRead)
                if (read != toRead) {
                    throw BackupException(
                        BackupErrorCode.INVALID_FORMAT,
                        "Неожиданный конец входного потока при шифровании",
                    )
                }
                remaining -= read.toLong()
                val isFinal = remaining == 0L
                val cipherText = encryptChunk(keySpec, baseNonce, header, chunkIndex, isFinal, inBuf, read)
                output.write(cipherText)
                chunkIndex += 1
            }

            ensureNoExtraBytes(plaintext)
            output.flush()
        } finally {
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    fun decrypt(
        input: InputStream,
        output: OutputStream,
        password: CharArray,
        limits: BackupLimits = BackupLimits(),
        targetDirectoryForSpaceCheck: File? = null,
        freeSpaceProvider: FreeSpaceProvider = defaultFreeSpaceProvider,
    ): Long {
        if (password.isEmpty()) {
            throw BackupException(BackupErrorCode.EMPTY_PASSWORD, "Пароль не может быть пустым")
        }

        val headerBytes = ByteArray(HEADER_BYTES)
        val headerRead = readFullyOrEof(input, headerBytes, HEADER_BYTES)
        if (headerRead < MAGIC.size || !startsWithMagic(headerBytes)) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Файл не является защищённым контейнером Sakuta",
            )
        }
        if (headerRead < HEADER_BYTES) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Повреждённый или усечённый заголовок контейнера",
            )
        }

        val parsed = decodeHeader(headerBytes, limits)

        if (targetDirectoryForSpaceCheck != null) {
            val required = parsed.plaintextLength + limits.freeSpaceSafetyMarginBytes
            val usable = freeSpaceProvider.usableSpaceBytes(targetDirectoryForSpaceCheck)
            if (usable < required) {
                throw BackupException(
                    BackupErrorCode.INSUFFICIENT_SPACE,
                    "Недостаточно свободного места (нужно $required байт, доступно $usable байт)",
                )
            }
        }

        val keyBytes = deriveKey(password, parsed.salt, parsed.iterations)
        val keySpec = SecretKeySpec(keyBytes, "AES")
        try {
            if (parsed.plaintextLength == 0L) {
                val cipherBuf = ByteArray(GCM_TAG_BYTES)
                val n = readFullyOrEof(input, cipherBuf, GCM_TAG_BYTES)
                if (n != GCM_TAG_BYTES) {
                    throw BackupException(
                        BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED,
                        "Усечённый контейнер резервной копии",
                    )
                }
                decryptChunk(keySpec, parsed.baseNonce, headerBytes, 0, isFinal = true, cipherBuf, GCM_TAG_BYTES)
                if (input.read() != -1) {
                    throw BackupException(
                        BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED,
                        "Лишние байты в конце контейнера",
                    )
                }
                output.flush()
                return 0L
            }

            val maxChunkCipherSize = parsed.chunkSize + GCM_TAG_BYTES
            val cipherBuf = ByteArray(maxChunkCipherSize)
            var remaining = parsed.plaintextLength
            var chunkIndex = 0

            while (remaining > 0L) {
                val plainLen = minOf(remaining, parsed.chunkSize.toLong()).toInt()
                val expectedCipherLen = plainLen + GCM_TAG_BYTES
                val read = readFullyOrEof(input, cipherBuf, expectedCipherLen)
                if (read != expectedCipherLen) {
                    throw BackupException(
                        BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED,
                        "Усечённый или повреждённый блок контейнера #$chunkIndex",
                    )
                }
                remaining -= plainLen.toLong()
                val isFinal = remaining == 0L
                val plain = decryptChunk(
                    keySpec = keySpec,
                    baseNonce = parsed.baseNonce,
                    headerBytes = headerBytes,
                    chunkIndex = chunkIndex,
                    isFinal = isFinal,
                    cipherBytes = cipherBuf,
                    cipherLen = expectedCipherLen,
                )
                output.write(plain)
                chunkIndex += 1
            }

            if (input.read() != -1) {
                throw BackupException(
                    BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED,
                    "Обнаружены лишние данные после конца контейнера",
                )
            }
            output.flush()
            return parsed.plaintextLength
        } finally {
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    private data class ParsedHeader(
        val version: Short,
        val iterations: Int,
        val salt: ByteArray,
        val baseNonce: ByteArray,
        val chunkSize: Int,
        val plaintextLength: Long,
    )

    private fun encodeHeader(
        version: Short,
        iterations: Int,
        salt: ByteArray,
        baseNonce: ByteArray,
        chunkSize: Int,
        plaintextLength: Long,
    ): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        buf.put(MAGIC)
        buf.putShort(version)
        buf.put(KDF_PBKDF2_HMAC_SHA256)
        buf.put(CIPHER_AES_256_GCM)
        buf.putInt(iterations)
        buf.put(salt)
        buf.put(baseNonce)
        buf.putInt(chunkSize)
        buf.putLong(plaintextLength)
        return buf.array()
    }

    private fun decodeHeader(headerBytes: ByteArray, limits: BackupLimits): ParsedHeader {
        val buf = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
        buf.position(MAGIC.size)
        val version = buf.short
        if (version != CURRENT_VERSION) {
            throw BackupException(
                BackupErrorCode.UNSUPPORTED_VERSION,
                "Неподдерживаемая версия контейнера: $version (поддерживается $CURRENT_VERSION)",
            )
        }
        val kdfId = buf.get()
        val cipherId = buf.get()
        if (kdfId != KDF_PBKDF2_HMAC_SHA256 || cipherId != CIPHER_AES_256_GCM) {
            throw BackupException(
                BackupErrorCode.UNSUPPORTED_VERSION,
                "Неподдерживаемые криптопараметры контейнера (kdf=$kdfId, cipher=$cipherId)",
            )
        }
        val iterations = buf.int
        if (iterations < limits.minAcceptedIterations || iterations > limits.maxAcceptedIterations) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Недопустимое число итераций KDF: $iterations",
            )
        }
        val salt = ByteArray(SALT_LEN).also(buf::get)
        val baseNonce = ByteArray(NONCE_LEN).also(buf::get)
        val chunkSize = buf.int
        if (chunkSize < 4 * 1024 || chunkSize > 1024 * 1024) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Недопустимый размер блока контейнера: $chunkSize",
            )
        }
        val plaintextLength = buf.long
        if (plaintextLength < 0L || plaintextLength > limits.maxPayloadBytes) {
            throw BackupException(
                BackupErrorCode.LIMIT_EXCEEDED,
                "Размер полезной нагрузки ($plaintextLength байт) превышает лимит (${limits.maxPayloadBytes} байт)",
            )
        }
        return ParsedHeader(version, iterations, salt, baseNonce, chunkSize, plaintextLength)
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun encryptChunk(
        keySpec: SecretKeySpec,
        baseNonce: ByteArray,
        headerBytes: ByteArray,
        chunkIndex: Int,
        isFinal: Boolean,
        plainBuf: ByteArray,
        plainLen: Int,
    ): ByteArray {
        val nonce = deriveChunkNonce(baseNonce, chunkIndex)
        val aad = buildChunkAad(headerBytes, chunkIndex, isFinal)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plainBuf, 0, plainLen)
    }

    private fun decryptChunk(
        keySpec: SecretKeySpec,
        baseNonce: ByteArray,
        headerBytes: ByteArray,
        chunkIndex: Int,
        isFinal: Boolean,
        cipherBytes: ByteArray,
        cipherLen: Int,
    ): ByteArray {
        val nonce = deriveChunkNonce(baseNonce, chunkIndex)
        val aad = buildChunkAad(headerBytes, chunkIndex, isFinal)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return try {
            cipher.doFinal(cipherBytes, 0, cipherLen)
        } catch (e: AEADBadTagException) {
            throw BackupException(
                BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED,
                "Неверный пароль или повреждённая резервная копия",
                e,
            )
        }
    }

    private fun deriveChunkNonce(baseNonce: ByteArray, chunkIndex: Int): ByteArray {
        val nonce = baseNonce.copyOf()
        nonce[8] = (nonce[8].toInt() xor ((chunkIndex ushr 24) and 0xFF)).toByte()
        nonce[9] = (nonce[9].toInt() xor ((chunkIndex ushr 16) and 0xFF)).toByte()
        nonce[10] = (nonce[10].toInt() xor ((chunkIndex ushr 8) and 0xFF)).toByte()
        nonce[11] = (nonce[11].toInt() xor (chunkIndex and 0xFF)).toByte()
        return nonce
    }

    private fun buildChunkAad(headerBytes: ByteArray, chunkIndex: Int, isFinal: Boolean): ByteArray {
        val buf = ByteBuffer.allocate(headerBytes.size + 4 + 1).order(ByteOrder.BIG_ENDIAN)
        buf.put(headerBytes)
        buf.putInt(chunkIndex)
        buf.put(if (isFinal) 1.toByte() else 0.toByte())
        return buf.array()
    }

    private fun startsWithMagic(bytes: ByteArray): Boolean {
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return true
    }

    private fun readFullyOrEof(input: InputStream, target: ByteArray, count: Int): Int {
        var offset = 0
        while (offset < count) {
            val n = input.read(target, offset, count - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }

    private fun ensureNoExtraBytes(input: InputStream) {
        val extra = try {
            input.read()
        } catch (_: EOFException) {
            -1
        }
        if (extra != -1) {
            throw BackupException(
                BackupErrorCode.LIMIT_EXCEEDED,
                "Фактический размер данных превышает заявленную длину или лимит",
            )
        }
    }
}
