package cloud.jiuling.remote.link

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The phone's locally saved peer record. Desktop permissions are managed on the desktop. */
internal class AndroidLinkPeerStore(
    context: Context,
    preferenceName: String = "jiuling-link-authorized-peer-v1",
    private val keyAlias: String = "jiuling-link-peer-grant-aes-v1",
) {
    private val preferences = context.applicationContext.getSharedPreferences(preferenceName, Context.MODE_PRIVATE)

    fun save(grant: LinkPeerGrant) = access {
        validate(grant)
        val plaintext = JSONObject()
            .put("version", FORMAT_VERSION)
            .put("pin", grant.pin)
            .put("route", grant.route)
            .put("name", grant.name)
            .put("phonePin", grant.phonePin)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: generateKey())
        val value = Base64.encodeToString(cipher.iv + cipher.doFinal(plaintext), Base64.NO_WRAP)
        if (!preferences.edit().putString(RECORD_KEY, value).commit()) throw LinkPeerStoreException()
    }

    fun load(): LinkPeerGrant? = access {
        val stored = preferences.getString(RECORD_KEY, null) ?: return@access null
        val combined = Base64.decode(stored, Base64.NO_WRAP)
        if (combined.size <= IV_BYTES + GCM_TAG_BYTES) throw LinkPeerStoreException()
        val iv = combined.copyOfRange(0, IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = existingKey() ?: throw LinkPeerStoreException()
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val value = JSONObject(String(cipher.doFinal(combined, IV_BYTES, combined.size - IV_BYTES), Charsets.UTF_8))
        if (value.getInt("version") != FORMAT_VERSION) throw LinkPeerStoreException()
        LinkPeerGrant(
            pin = value.getString("pin"),
            route = value.getString("route"),
            name = value.getString("name"),
            phonePin = value.getString("phonePin"),
        ).also(::validate)
    }

    fun forget() = access {
        if (!preferences.edit().remove(RECORD_KEY).commit()) throw LinkPeerStoreException()
    }

    private fun <T> access(action: () -> T): T = synchronized(STORE_LOCK) {
        try {
            action()
        } catch (error: LinkPeerStoreException) {
            throw error
        } catch (_: Exception) {
            throw LinkPeerStoreException()
        }
    }

    private fun existingKey(): SecretKey? = KeyStore.getInstance(ANDROID_KEYSTORE).run {
        load(null)
        getKey(keyAlias, null) as? SecretKey
    }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun validate(grant: LinkPeerGrant) {
        if (!PIN_PATTERN.matches(grant.pin) || !PIN_PATTERN.matches(grant.phonePin) ||
            !ROUTE_PATTERN.matches(grant.route) || !isValidLinkDeviceName(grant.name)) {
            throw LinkPeerStoreException()
        }
    }

    private companion object {
        val STORE_LOCK = Any()
        const val RECORD_KEY = "encrypted-grant"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FORMAT_VERSION = 1
        const val GCM_TAG_BITS = 128
        const val IV_BYTES = 12
        const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
        val PIN_PATTERN = Regex("[A-Za-z0-9_-]{43}")
        val ROUTE_PATTERN = Regex("[A-Za-z0-9_-]{32}")
    }
}

internal data class LinkPeerGrant(val pin: String, val route: String, val name: String, val phonePin: String) {
    override fun toString() = "LinkPeerGrant(<redacted>)"
}

internal class LinkPeerStoreException : IllegalStateException("Could not securely access the Jiuling Link peer grant")
