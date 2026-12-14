package cloud.jiuling.remote

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cloud.jiuling.remote.link.AndroidLinkIdentityStore
import cloud.jiuling.remote.link.AndroidLinkPairingClient
import cloud.jiuling.remote.link.LinkIdentityException
import org.junit.Assert.assertThrows
import cloud.jiuling.remote.link.AndroidLinkPeerStore
import cloud.jiuling.remote.link.LinkInvitationParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

@RunWith(AndroidJUnit4::class)
class NativePairingActivityTest {
    @Test
    fun pairsThroughNativeFormAndRestoresSavedPeerAfterRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val relayUrl = requireNotNull(arguments.getString("relayUrl"))
        val invitationUrl = requireNotNull(arguments.getString("invitationUrl"))
        val store = AndroidLinkPeerStore(context)
        assertNull("Use a fresh isolated APK for the fixture", store.load())

        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            awaitStatus(activity, R.string.pairing_title)
            submit(activity, "invalid invitation")
            awaitInstruction(activity, context.getString(R.string.pairing_invalid))
            assertNull(store.load())

            val code = fetchInvitation(invitationUrl)
            val invite = LinkInvitationParser.parse(code)
            activity.onActivity { it.pairingClient = AndroidLinkPairingClient(relayUrl, "Huawei native client") }
            submit(activity, code)
            awaitStatus(activity, R.string.pairing_saved)
            val grant = store.load()
            assertNotNull(grant)
            assertEquals(invite.desktopPin, grant?.pin)
            assertNotEquals(invite.route, grant?.route)
            val browseCatalog = arguments.getString("catalog") == "true"
            assertEquals(if (browseCatalog) "Jiuling desktop fixture" else "Desktop protocol test", grant?.name)

            activity.recreate()
            awaitStatus(activity, R.string.pairing_saved)
            activity.onActivity {
                val field = it.findViewById<EditText>(R.id.pairing_invitation)
                assertEquals(View.GONE, field.visibility)
                assertEquals("", field.text.toString())
            }
            if (browseCatalog) {
                val client = AndroidLinkPairingClient(relayUrl, "Huawei native client")
                val identity = requireNotNull(AndroidLinkIdentityStore().loadExisting())
                val saved = requireNotNull(grant)
                assertEquals(saved.phonePin, identity.pin)
                assertThrows(LinkIdentityException::class.java) {
                    val differentPin = (if (identity.pin.first() == 'A') 'B' else 'A') + identity.pin.drop(1)
                    client.resume(identity, saved.copy(phonePin = differentPin))
                }
                activity.onActivity {
                    it.pairingClient = client
                    assertTrue(it.findViewById<View>(R.id.pairing_primary).performClick())
                }
                awaitStatus(activity, R.string.workspace_title)
                assertRows(activity, "Native reconnect fixture A", "Native reconnect fixture B")
                if (arguments.getString("capture") == "true") capture("native-workspaces.png")
                activity.onActivity {
                    val list = it.findViewById<LinearLayout>(R.id.catalog_items)
                    assertTrue(list.getChildAt(0).performClick())
                }
                awaitStatus(activity, R.string.session_catalog_title)
                assertRows(activity, "Reconnect test session", context.getString(R.string.session_running, "Second synthetic session"))
                val captureScreens = arguments.getString("capture") == "true"
                if (captureScreens) capture("native-session-catalog.png")
                if (arguments.getString("history") == "true") {
                    activity.onActivity {
                        val list = it.findViewById<LinearLayout>(R.id.catalog_items)
                        assertTrue(list.getChildAt(0).performClick())
                    }
                    awaitStatus(activity, R.string.history_title)
                    assertMessages(activity, "Follow-up question from the phone", "Latest reply from the desktop")
                    if (captureScreens) capture("native-history-latest.png")
                    activity.onActivity {
                        assertTrue(it.findViewById<View>(R.id.history_older_button).performClick())
                    }
                    awaitStatus(activity, R.string.history_title)
                    assertMessages(activity, "Earlier question from the phone", "Earlier reply from the desktop")
                    activity.onActivity { assertNull(it.findViewById<View>(R.id.history_older_button)) }
                    if (captureScreens) capture("native-history-earlier.png")
                    activity.onActivity { assertTrue(it.findViewById<View>(R.id.pairing_secondary).performClick()) }
                    awaitStatus(activity, R.string.session_catalog_title)
                }
                if (arguments.getString("live") == "true") verifyLive(activity, captureScreens)
                assertEquals(saved, store.load())
            } else if (arguments.getString("capture") == "true") {
                capture("native-pairing-saved.png")
            }
        }
    }

    private fun verifyLive(activity: ActivityScenario<MainActivity>, captureScreens: Boolean) {
        activity.onActivity {
            val list = it.findViewById<LinearLayout>(R.id.catalog_items)
            assertTrue(list.getChildAt(0).performClick())
        }
        awaitStatus(activity, R.string.history_title)
        activity.onActivity { assertTrue(it.findViewById<View>(R.id.history_live_button).performClick()) }
        awaitStatus(activity, R.string.live_title)
        awaitText(activity) { "Live question from the phone" in displayedMessages(it) }
        if (captureScreens) capture("native-live-first.png")
        awaitText(activity) { "Live reply from the desktop" in displayedMessages(it) }
        assertMessages(
            activity,
            "Follow-up question from the phone",
            "Latest reply from the desktop",
            "Live question from the phone",
            "Recovered question from the phone",
            "Live reply from the desktop",
        )
        if (captureScreens) capture("native-live-recovered.png")
        if (InstrumentationRegistry.getArguments().getString("writes") == "true") {
            activity.onActivity {
                it.findViewById<EditText>(R.id.live_draft).setText("Native round trip")
                assertTrue(it.findViewById<View>(R.id.live_send).performClick())
            }
            awaitText(activity) { it.findViewById<TextView>(R.id.live_write_notice)?.text == "桌面已接受消息。" }
            assertTrue("Native round trip" in activityMessages(activity))
            if (captureScreens) capture("native-live-send-accepted.png")
            activity.onActivity { assertTrue(it.findViewById<View>(R.id.live_cancel).performClick()) }
            awaitText(activity) { it.findViewById<TextView>(R.id.live_write_notice)?.text == "桌面已接受停止请求。" }
            activity.onActivity {
                it.findViewById<EditText>(R.id.live_draft).setText("Native uncertain delivery")
                assertTrue(it.findViewById<View>(R.id.live_send).performClick())
            }
            awaitStatus(activity, R.string.live_title)
            awaitText(activity) { it.findViewById<TextView>(R.id.pairing_instruction).text == it.getString(R.string.live_uncertain) }
            if (captureScreens) capture("native-live-uncertain.png")
        }
        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        awaitStatus(activity, R.string.session_catalog_title)
    }

    private fun assertRows(activity: ActivityScenario<MainActivity>, vararg expected: String) {
        activity.onActivity {
            val list = it.findViewById<LinearLayout>(R.id.catalog_items)
            assertEquals(expected.toList(), list.children.map { row -> (row as TextView).text.toString() }.toList())
        }
    }

    private fun assertMessages(activity: ActivityScenario<MainActivity>, vararg expected: String) {
        activity.onActivity { assertEquals(expected.toList(), displayedMessages(it)) }
    }

    private fun activityMessages(activity: ActivityScenario<MainActivity>): List<String> {
        var messages = emptyList<String>()
        activity.onActivity { messages = displayedMessages(it) }
        return messages
    }

    private fun displayedMessages(activity: MainActivity): List<String> =
        activity.findViewById<LinearLayout>(R.id.catalog_items).children.mapNotNull { row ->
            row.findViewById<TextView>(R.id.history_message_body)?.text?.toString()
        }.toList()

    private fun capture(file: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        instrumentation.targetContext.openFileOutput(file, 0).use {
            assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun submit(activity: ActivityScenario<MainActivity>, text: String) {
        activity.onActivity {
            it.findViewById<EditText>(R.id.pairing_invitation).setText(text)
            assertTrue(it.findViewById<View>(R.id.pairing_primary).performClick())
        }
    }

    private fun awaitStatus(activity: ActivityScenario<MainActivity>, expected: Int) = awaitText(activity) {
        it.findViewById<TextView>(R.id.pairing_status).text.toString() == it.getString(expected)
    }

    private fun awaitInstruction(activity: ActivityScenario<MainActivity>, expected: String) = awaitText(activity) {
        it.findViewById<TextView>(R.id.pairing_instruction).text.toString() == expected
    }

    private fun awaitText(activity: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            var matched = false
            activity.onActivity { matched = condition(it) }
            if (matched) return
            SystemClock.sleep(50)
        }
        throw AssertionError("The pairing screen did not reach the expected state")
    }

    private fun fetchInvitation(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        return try {
            connection.inputStream.bufferedReader().use { it.readText().trim() }
        } finally {
            connection.disconnect()
        }
    }
}
