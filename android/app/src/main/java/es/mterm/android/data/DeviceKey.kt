package es.mterm.android.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import es.mterm.android.core.MtermException
import es.mterm.android.core.Native
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * La clave SSH del dispositivo (ed25519). La privada se guarda en un fichero
 * cifrado con AES-GCM; la clave AES vive en el Android Keystore y no sale de él.
 */
class DeviceKey(private val context: Context) {
    private val file get() = File(context.filesDir, "device_key.enc")

    /** A un temporal y renombrado: si el proceso muere a mitad, queda la clave anterior entera. */
    private fun writeAtomically(bytes: ByteArray) {
        val tmp = File(context.filesDir, "device_key.enc.tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) throw java.io.IOException("no se pudo guardar la clave")
    }
    @Volatile private var cached: String? = null

    val exists: Boolean get() = file.exists()

    /** La privada en OpenSSH; la genera la primera vez. */
    @Synchronized
    fun privatePem(): String {
        cached?.let { return it }
        val pem = if (file.exists()) readStored() else generate()
        cached = pem
        return pem
    }

    fun publicLine(restricted: Boolean): String = Native.publicLine(privatePem(), null, restricted)

    /** Sustituye la clave por una nueva (la antigua deja de servir en los servidores). */
    @Synchronized
    fun regenerate() {
        cached = null
        file.delete()
        privatePem()
    }

    /** Importa una privada OpenSSH (con frase si la tiene). */
    @Synchronized
    fun import(pem: String, passphrase: String?) {
        val plain = Native.normalizeKey(pem, passphrase)
        writeAtomically(encrypt(plain))
        cached = plain
    }

    /**
     * La privada guardada. Si no se puede descifrar (la clave del Keystore no es
     * la que la cifró: datos copiados de otro móvil, Keystore borrado…), error
     * legible en vez de una excepción de cifrado que nadie espera.
     */
    private fun readStored(): String = try {
        decrypt(file.readBytes())
    } catch (e: GeneralSecurityException) {
        throw MtermException("error\nNo se puede leer la clave del móvil (¿datos traídos de otro móvil?). Genera una nueva en «Clave del móvil».")
    }

    private fun generate(): String {
        val pem = Native.generateKey("mterm-android@${Build.MODEL.replace(' ', '-')}")
        writeAtomically(encrypt(pem))
        return pem
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(text: String): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        return c.iv + c.doFinal(text.toByteArray())
    }

    private fun decrypt(data: ByteArray): String {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, data, 0, IV_LEN))
        return String(c.doFinal(data, IV_LEN, data.size - IV_LEN))
    }

    private companion object {
        const val ALIAS = "mterm-device-key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LEN = 12
    }
}
