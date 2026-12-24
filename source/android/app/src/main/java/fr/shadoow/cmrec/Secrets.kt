package fr.shadoow.cmrec

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Clés et jetons, chiffrés avec une clé AES du Keystore Android qui ne peut pas en sortir. */
object Secrets {
    const val SERVER = "server"
    const val NOTION = "notion"
    const val DISCORD = "discord"
    fun ai(provider: String) = "ai_$provider"

    private const val ALIAS = "cmrec_secrets"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    @Synchronized
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    fun set(ctx: Context, name: String, value: String?) {
        // un jeton collé depuis un site arrive souvent avec des espaces ou un retour à la ligne
        val v = value?.filterNot { it.isWhitespace() || it.isISOControl() }
        if (v.isNullOrEmpty()) { sp(ctx).edit().remove(name).commit(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(v.toByteArray())
        sp(ctx).edit().putString(name, Base64.encodeToString(out, Base64.NO_WRAP)).commit()
    }

    /** null si absent, ou illisible (clé du Keystore perdue) : l'utilisateur devra le ressaisir. */
    fun get(ctx: Context, name: String): String? {
        val b = sp(ctx).getString(name, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        return runCatching {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
                doFinal(b, 12, b.size - 12).decodeToString()
            }
        }.getOrNull()
    }

    fun has(ctx: Context, name: String) = sp(ctx).contains(name)
}
