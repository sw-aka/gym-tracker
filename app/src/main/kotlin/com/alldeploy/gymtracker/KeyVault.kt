package com.alldeploy.gymtracker

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.alldeploy.gymtracker.git.SshKeys
import java.io.File
import java.io.FileOutputStream
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The stored private key can no longer be decrypted (for example after a move to a new phone). */
class KeyLostException(cause: Throwable? = null) :
    Exception("This phone's key can no longer be read. Make a new key in Settings and add it to the repository.", cause)

/**
 * Holds the app's SSH identity.
 *
 * The private key is stored encrypted with an AES-GCM key that lives in
 * the Android Keystore and cannot leave the device. It is decrypted only
 * when [load] is called, for the duration of one SSH operation; nothing
 * caches it. The public key line is stored in the clear so the Settings
 * screen can show it without touching the private key.
 */
class KeyVault(context: Context) {
    private val dir = File(context.filesDir, "identity")
    private val privateFile = File(dir, "id_ed25519.enc")
    private val publicFile = File(dir, "id_ed25519.pub")

    /** The deploy key line to paste into the remote. Creates the identity on first use. */
    @Synchronized
    fun publicLine(): String {
        ensureExists()
        return publicFile.readText().trim()
    }

    /** Decrypts and returns the key pair. Throws [KeyLostException] if the stored key cannot be decrypted. */
    @Synchronized
    fun load(): KeyPair {
        ensureExists()
        val plain = try {
            decrypt(privateFile.readBytes())
        } catch (e: Exception) {
            throw KeyLostException(e)
        }
        try {
            return SshKeys.decodePrivate(plain)
        } finally {
            plain.fill(0)
        }
    }

    /** Throws the identity away and makes a new one. The old public key stops working. */
    @Synchronized
    fun regenerate() {
        // Also replace the wrapping key: a damaged one would make every new identity fail.
        try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(ALIAS)
        } catch (_: Exception) {
            // Then [encrypt] makes a new one under the same name.
        }
        privateFile.delete()
        publicFile.delete()
        ensureExists()
    }

    private fun ensureExists() {
        if (privateFile.exists()) {
            if (publicFile.exists() && publicFile.length() > 0) return
            // The remote knows this key, so a new one would stop the backup.
            val kept = try {
                decrypt(privateFile.readBytes())
            } catch (_: Exception) {
                null
            }
            if (kept != null) {
                try {
                    return writePublic(SshKeys.decodePrivate(kept))
                } finally {
                    kept.fill(0)
                }
            }
        }
        dir.mkdirs()
        val pair = SshKeys.generate()
        val plain = SshKeys.encodePrivate(pair)
        try {
            writeAtomically(privateFile, encrypt(plain))
        } finally {
            plain.fill(0)
        }
        writePublic(pair)
    }

    private fun writePublic(pair: KeyPair) =
        writeAtomically(publicFile, (SshKeys.publicLine(pair, COMMENT) + "\n").toByteArray())

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(bytes)
            it.fd.sync()
        }
        if (!tmp.renameTo(target)) error("could not store ${target.name}")
    }

    private fun existingWrappingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(ALIAS, null) as? SecretKey
    }

    /** Only used when encrypting a new identity: decryption must never invent a key. */
    private fun wrappingKeyForNewIdentity(): SecretKey {
        existingWrappingKey()?.let { return it }
        return newWrappingKey()
    }

    private fun newWrappingKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    /**
     * Encrypts a new identity, which replaces the stored one, so the wrapping key protects nothing
     * else. An entry in the Keystore that is broken fails here every time. It is then replaced,
     * once: otherwise "Make new key" could never work again. [decrypt] never does this.
     */
    private fun encrypt(plain: ByteArray): ByteArray =
        try {
            encryptWith(wrappingKeyForNewIdentity(), plain)
        } catch (e: Exception) {
            if (e !is GeneralSecurityException && e !is ProviderException) throw e
            encryptWith(newWrappingKey(), plain)
        }

    /** Layout: 1 byte version, 12 byte nonce (chosen by the Keystore), ciphertext with tag. */
    private fun encryptWith(key: SecretKey, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }
        val nonce = cipher.iv
        check(nonce.size == NONCE_BYTES)
        return byteArrayOf(VERSION) + nonce + cipher.doFinal(plain)
    }

    private fun decrypt(stored: ByteArray): ByteArray {
        require(stored.size > 1 + NONCE_BYTES && stored[0] == VERSION) { "unknown key file format" }
        val key = existingWrappingKey() ?: error("the wrapping key is gone")
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, stored, 1, NONCE_BYTES))
        }
        return cipher.doFinal(stored, 1 + NONCE_BYTES, stored.size - 1 - NONCE_BYTES)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "gymtracker-ssh-wrap"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val COMMENT = "gym-tracker"
        const val VERSION: Byte = 1
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}
