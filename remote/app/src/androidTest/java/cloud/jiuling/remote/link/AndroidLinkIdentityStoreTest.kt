package cloud.jiuling.remote.link

import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidLinkIdentityStoreTest {
    @Test
    fun createsNonExportableIdentityAndReusesSameCertificate() {
        val alias = "jiuling-link-test-identity"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore.deleteEntry(alias)
        try {
            val first = AndroidLinkIdentityStore(alias).loadOrCreate()
            val second = AndroidLinkIdentityStore(alias).loadOrCreate()
            val pool = Executors.newFixedThreadPool(4)
            try {
                val simultaneous = (1..4).map { pool.submit<LinkLocalIdentity> { AndroidLinkIdentityStore(alias).loadOrCreate() } }
                    .map { it.get() }
                assertTrue(simultaneous.all { it.pin == first.pin && it.certificate == first.certificate })
            } finally {
                pool.shutdownNow()
            }
            assertEquals("EC", first.privateKey.algorithm)
            assertEquals("SHA-256 SPKI pin", 43, first.pin.length)
            assertTrue(first.pin.matches(Regex("[A-Za-z0-9_-]{43}")))
            assertEquals(first.pin, second.pin)
            assertEquals(first.certificate, second.certificate)
            assertNull("Private key must not be exportable", first.privateKey.encoded)
            assertNotNull(first.certificate.publicKey.encoded)
            assertEquals(KeyProperties.KEY_ALGORITHM_EC, first.certificate.publicKey.algorithm)
            assertFalse(first.toString().contains(first.pin))
            first.certificate.checkValidity()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            context.openFileOutput("link-public-identity.txt", android.content.Context.MODE_PRIVATE).bufferedWriter().use {
                it.write(first.pin + "\n" + Base64.getEncoder().encodeToString(first.certificate.encoded))
            }
        } finally {
            keyStore.deleteEntry(alias)
        }
    }
}
