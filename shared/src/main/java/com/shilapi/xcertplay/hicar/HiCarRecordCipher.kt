package com.shilapi.xcertplay.hicar

import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-128-CTR record cipher used by both the DMSDP control channel and the HiSight media channel.
 *
 * The authenticated HiChain key may be 16 or 32 bytes; the first 16 bytes are the AES-128 key and a
 * fresh random 16-byte IV prefixes every record. There is no MAC on the record itself: integrity
 * comes from the HiChain handshake, which is why this class is only ever constructed with a key
 * that a completed authentication produced.
 *
 * One `Cipher` is kept per instance and only re-initialised per record. Building it through
 * `Cipher.getInstance` costs a provider lookup and an allocation on every call, and the video path
 * calls this class once per RTP record - hundreds of times a second. Every method is synchronized,
 * so the shared instance is safe. `IvParameterSpec` and `doFinal` also accept offsets, so a record
 * is decrypted straight out of the caller's buffer: no copy of the IV-prefixed payload, no copy of
 * the IV.
 */
internal class HiCarRecordCipher(sessionKey: ByteArray, private val maxRecordBytes: Int = 1400) {
    private var key: ByteArray? = Arrays.copyOf(sessionKey, AES_KEY_BYTES)
    private var keySpec: SecretKeySpec? = null
    private var engine: Cipher? = null
    private val random = SecureRandom()

    init {
        require(sessionKey.size == 16 || sessionKey.size == 32) { "authenticated key size" }
        require(maxRecordBytes in 17..10 * 1024 * 1024) { "record size" }
    }

    @Synchronized
    fun encrypt(plain: ByteArray): ByteArray {
        require(plain.isNotEmpty() && plain.size + IV_BYTES < maxRecordBytes) { "cipher record size" }
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        return join(iv, transform(plain, 0, plain.size, iv, 0))
    }

    @Synchronized
    fun decrypt(record: ByteArray): ByteArray = decrypt(record, 0, record.size)

    /**
     * Decrypts [length] bytes of [record] starting at [offset]: sixteen IV bytes first, ciphertext
     * after. Returns the plaintext alone; the input is neither copied nor modified.
     */
    @Synchronized
    fun decrypt(record: ByteArray, offset: Int, length: Int): ByteArray {
        require(
            length > IV_BYTES && length < maxRecordBytes &&
                offset >= 0 && offset + length <= record.size,
        ) { "cipher record size" }
        return transform(record, offset + IV_BYTES, length - IV_BYTES, record, offset)
    }

    @Synchronized
    fun clear() {
        key?.let { Arrays.fill(it, 0) }
        key = null
        keySpec = null
        engine = null
    }

    /**
     * CTR mode is symmetric, so both directions run through `ENCRYPT_MODE` with the IV in force.
     * The IV is copied by [IvParameterSpec]'s constructor, never retained from the record.
     */
    private fun transform(
        data: ByteArray,
        dataOffset: Int,
        dataLength: Int,
        ivSource: ByteArray,
        ivOffset: Int,
    ): ByteArray {
        val material = key ?: throw IOException("cipher closed")
        return try {
            val spec = keySpec ?: SecretKeySpec(material, "AES").also { keySpec = it }
            val cipher = engine ?: Cipher.getInstance(TRANSFORMATION).also { engine = it }
            cipher.init(Cipher.ENCRYPT_MODE, spec, IvParameterSpec(ivSource, ivOffset, IV_BYTES))
            cipher.doFinal(data, dataOffset, dataLength)
        } catch (failure: GeneralSecurityException) {
            throw IOException("cipher unavailable", failure)
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/CTR/NoPadding"
        const val AES_KEY_BYTES = 16
        const val IV_BYTES = 16
    }
}
