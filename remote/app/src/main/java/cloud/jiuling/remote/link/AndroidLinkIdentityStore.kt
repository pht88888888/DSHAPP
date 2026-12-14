package cloud.jiuling.remote.link

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date
import javax.security.auth.x500.X500Principal

/** Android Keystore-backed identity material for the mobile endpoint. Never exports the private key. */
class AndroidLinkIdentityStore internal constructor(
    private val alias: String = DEFAULT_ALIAS,
) {
    fun loadOrCreate(): LinkLocalIdentity = synchronized(KEYSTORE_LOCK) {
        val store = keyStore()
        if (!store.containsAlias(alias)) createKey()
        readIdentity(keyStore()) ?: throw LinkIdentityException()
    }

    internal fun loadExisting(): LinkLocalIdentity? = synchronized(KEYSTORE_LOCK) {
        readIdentity(keyStore())
    }

    private fun readIdentity(store: KeyStore): LinkLocalIdentity? {
        if (!store.containsAlias(alias)) return null
        val key = store.getKey(alias, null) as? PrivateKey ?: throw LinkIdentityException()
        val certificate = store.getCertificate(alias) as? X509Certificate ?: throw LinkIdentityException()
        certificate.checkValidity(Date())
        val publicKey = certificate.publicKey as? ECPublicKey ?: throw LinkIdentityException()
        if (!isNistP256(publicKey.params) || key.algorithm != "EC") throw LinkIdentityException()
        val pin = Base64.getUrlEncoder().withoutPadding().encodeToString(
            java.security.MessageDigest.getInstance("SHA-256").digest(publicKey.encoded),
        )
        if (pin.length != 43) throw LinkIdentityException()
        return LinkLocalIdentity(key, certificate, pin)
    }

    private fun isNistP256(actual: ECParameterSpec): Boolean = try {
        val expected = AlgorithmParameters.getInstance("EC").apply {
            init(ECGenParameterSpec("secp256r1"))
        }.getParameterSpec(ECParameterSpec::class.java)
        actual.curve.field == expected.curve.field && actual.curve.a == expected.curve.a &&
            actual.curve.b == expected.curve.b && actual.generator == expected.generator &&
            actual.order == expected.order && actual.cofactor == expected.cofactor
    } catch (_: Exception) {
        false
    }

    private fun createKey() {
        val now = System.currentTimeMillis()
        val randomSerial = ByteArray(16).also(SecureRandom()::nextBytes).let { BigInteger(1, it) }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
            .setCertificateSubject(X500Principal("CN=DSH Link endpoint"))
            .setCertificateSerialNumber(randomSerial)
            .setCertificateNotBefore(Date(now - CERT_CLOCK_SKEW_MS))
            .setCertificateNotAfter(Date(now + CERT_LIFETIME_MS))
            .setUserAuthenticationRequired(false)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER).apply {
            initialize(spec)
            generateKeyPair()
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }

    companion object {
        private val KEYSTORE_LOCK = Any()
        private const val DEFAULT_ALIAS = "jiuling-link-v1-identity"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val CERT_CLOCK_SKEW_MS = 60_000L
        private const val CERT_LIFETIME_MS = 5L * 365 * 24 * 60 * 60 * 1000
    }
}

class LinkLocalIdentity internal constructor(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
    val pin: String,
) {
    override fun toString(): String = "LinkLocalIdentity(pin=<redacted>, privateKey=<AndroidKeyStore>, certificate=<redacted>)"
}

class LinkIdentityException : IllegalStateException("Could not load the secure Jiuling Link identity")
