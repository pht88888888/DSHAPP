package cloud.jiuling.remote.link

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class AndroidLinkPeerStoreTest {
    @Test
    fun encryptsAndPersistsGrantThenRevokes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = System.nanoTime().toString()
        val prefs = "peer-store-test-$suffix"
        val alias = "jiuling-peer-test-$suffix"
        val store = AndroidLinkPeerStore(context, prefs, alias)
        val grant = LinkPeerGrant("A".repeat(43), "B".repeat(32), "Test desktop", "C".repeat(43))
        try {
            store.save(grant)
            val raw = context.getSharedPreferences(prefs, 0).getString("encrypted-grant", "") ?: ""
            assertTrue(raw.isNotEmpty())
            assertFalse(raw.contains(grant.pin))
            assertFalse(raw.contains(grant.route))
            assertEquals(grant, AndroidLinkPeerStore(context, prefs, alias).load())
            store.forget()
            assertNull(store.load())
            assertTrue(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(alias))
        } finally {
            store.forget()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            context.getSharedPreferences(prefs, 0).edit().clear().commit()
        }
    }

    @Test
    fun rejectsInvalidPeerGrantAndAuthenticatedCiphertextTampering() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = System.nanoTime().toString()
        val prefs = "peer-store-test-$suffix"
        val alias = "jiuling-peer-test-$suffix"
        val store = AndroidLinkPeerStore(context, prefs, alias)
        try {
            assertThrows(LinkPeerStoreException::class.java) {
                store.save(LinkPeerGrant("bad", "B".repeat(32), "Test desktop", "C".repeat(43)))
            }
            store.save(LinkPeerGrant("A".repeat(43), "B".repeat(32), "Test desktop", "C".repeat(43)))
            val preferences = context.getSharedPreferences(prefs, 0)
            val value = Base64.decode(preferences.getString("encrypted-grant", null)!!, Base64.NO_WRAP)
            value[value.lastIndex] = (value.last().toInt() xor 1).toByte()
            assertTrue(preferences.edit().putString("encrypted-grant", Base64.encodeToString(value, Base64.NO_WRAP)).commit())
            assertThrows(LinkPeerStoreException::class.java) { store.load() }
        } finally {
            store.forget()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            context.getSharedPreferences(prefs, 0).edit().clear().commit()
        }
    }
}
