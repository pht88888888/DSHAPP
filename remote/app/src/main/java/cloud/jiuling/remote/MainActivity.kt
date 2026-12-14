package cloud.jiuling.remote

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.text.TextUtils
import cloud.jiuling.remote.link.AndroidLinkCatalog
import cloud.jiuling.remote.link.CatalogFailure
import cloud.jiuling.remote.link.HistoryBoundary
import cloud.jiuling.remote.link.LinkIdentityException
import cloud.jiuling.remote.link.RemoteHistoryMessage
import cloud.jiuling.remote.link.RemoteHistoryPage
import cloud.jiuling.remote.link.RemoteSession
import cloud.jiuling.remote.link.LinkTlsException
import cloud.jiuling.remote.link.RemoteWorkspace
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import cloud.jiuling.remote.link.AndroidLinkIdentityStore
import cloud.jiuling.remote.link.AndroidLinkPairingClient
import cloud.jiuling.remote.link.AndroidLinkPeerStore
import cloud.jiuling.remote.link.InvitationParseException
import cloud.jiuling.remote.link.InvitationParseFailure
import cloud.jiuling.remote.link.LinkPeerGrant
import cloud.jiuling.remote.link.LinkPeerStoreException
import cloud.jiuling.remote.link.PairingFailure
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReference

class MainActivity : AppCompatActivity() {
    private val store by lazy { AndroidLinkPeerStore(applicationContext) }
    internal var pairingClient = AndroidLinkPairingClient()
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var instruction: TextView
    private lateinit var invitation: EditText
    private lateinit var primary: MaterialButton
    private lateinit var secondary: MaterialButton
    private lateinit var catalog: LinearLayout
    private lateinit var composerSlot: LinearLayout
    private var operation: Future<*>? = null
    private var generation = 0
    private var exitLive: (() -> Unit)? = null
    private val liveBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { exitLive?.invoke() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, liveBack)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = color(R.color.remote_background)
        window.navigationBarColor = color(R.color.remote_background)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        scroll = ScrollView(this).apply {
            setBackgroundColor(color(R.color.remote_background))
            clipToPadding = false
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(24), dp(24), dp(24), dp(28))
        }
        scroll.addView(content)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }

        content.addView(label(getString(R.string.app_title), 30f, heading = true))
        content.addView(label(getString(R.string.app_subtitle), 15f), margin(4))
        content.addView(connectionCard(), margin(26))
        setContentView(scroll)
        content.requestFocus()
        ViewCompat.requestApplyInsets(scroll)
        loadSavedPeer()
    }

    private fun connectionCard(): View = MaterialCardView(this).apply {
        radius = dp(22).toFloat()
        cardElevation = 0f
        strokeWidth = dp(1)
        strokeColor = color(R.color.remote_border)
        setCardBackgroundColor(color(R.color.remote_surface))
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(20))
        }
        status = label("", 20f, heading = true).apply {
            id = R.id.pairing_status
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        instruction = label("", 15f).apply {
            id = R.id.pairing_instruction
            setLineSpacing(dp(3).toFloat(), 1f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        invitation = EditText(context).apply {
            id = R.id.pairing_invitation
            setHint(R.string.pairing_invitation)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_DONE
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            filters = arrayOf(InputFilter.LengthFilter(220))
            setTextColor(color(R.color.remote_text))
            setHintTextColor(color(R.color.remote_muted))
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_DONE || !primary.isEnabled) false
                else primary.performClick()
            }
        }
        primary = MaterialButton(context).apply {
            id = R.id.pairing_primary
            backgroundTintList = ColorStateList.valueOf(color(R.color.remote_accent))
            setTextColor(color(R.color.remote_surface))
            isAllCaps = false
        }
        secondary = MaterialButton(context).apply {
            id = R.id.pairing_secondary
            backgroundTintList = ColorStateList.valueOf(color(R.color.remote_accent_soft))
            setTextColor(color(R.color.remote_accent))
            isAllCaps = false
        }
        column.addView(status)
        column.addView(instruction, margin(8))
        catalog = LinearLayout(context).apply {
            id = R.id.catalog_items
            orientation = LinearLayout.VERTICAL
        }
        column.addView(invitation, margin(16))
        column.addView(catalog, margin(12))
        composerSlot = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(composerSlot, margin(10))
        column.addView(primary, margin(14))
        column.addView(secondary, margin(4))
        addView(column)
    }

    private fun loadSavedPeer() {
        show(R.string.pairing_loading, R.string.pairing_loading_detail)
        runOperation({ store.load() }) { result ->
            result.onSuccess { if (it == null) showInvitation() else showPaired(it) }
                .onFailure { showStoreError() }
        }
    }

    private fun showInvitation(message: Int = R.string.pairing_instructions) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            show(R.string.pairing_unavailable, R.string.pairing_android_version)
            return
        }
        show(R.string.pairing_title, message)
        invitation.visibility = View.VISIBLE
        primaryAction(R.string.pairing_start, ::startPairing)
    }

    private fun startPairing() {
        val code = invitation.text.toString().trim()
        if (code.isEmpty()) {
            invitation.setError(getString(R.string.pairing_invalid))
            return
        }
        invitation.text.clear()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(invitation.windowToken, 0)
        show(R.string.pairing_waiting, R.string.pairing_waiting_detail)
        secondaryAction(R.string.pairing_cancel) {
            cancelOperation()
            loadSavedPeer()
        }
        val client = pairingClient
        runOperation({
            val identity = AndroidLinkIdentityStore().loadOrCreate()
            client.pair(identity, code).use { channel ->
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                LinkPeerGrant(channel.desktopPin, channel.route, channel.computerName, identity.pin).also(store::save)
            }
        }) { result ->
            result.onSuccess(::showPaired).onFailure { error ->
                val message = when (error) {
                    is InvitationParseException -> if (error.failure == InvitationParseFailure.EXPIRED) {
                        R.string.pairing_expired
                    } else R.string.pairing_invalid
                    is PairingFailure -> if (error.failureCode == "expired") R.string.pairing_expired else R.string.pairing_failed
                    is LinkPeerStoreException -> R.string.pairing_save_failed
                    else -> R.string.pairing_failed
                }
                showInvitation(message)
            }
        }
    }

    private fun showPaired(peer: LinkPeerGrant) {
        show(R.string.pairing_saved, R.string.pairing_saved_detail)
        instruction.text = getString(R.string.pairing_saved_detail, peer.name)
        primaryAction(R.string.workspace_view) { loadWorkspaces(peer) }
        secondaryAction(R.string.pairing_forget, ::confirmForget)
    }

    private fun loadWorkspaces(peer: LinkPeerGrant) {
        loadCatalog(peer, { showPaired(peer) }, AndroidLinkCatalog::listWorkspaces) { workspaces ->
            showWorkspaceList(peer, workspaces)
        }
    }

    private fun showWorkspaceList(peer: LinkPeerGrant, workspaces: List<RemoteWorkspace>) {
        show(R.string.workspace_title, if (workspaces.isEmpty()) R.string.workspace_empty else R.string.workspace_pick)
        secondaryAction(R.string.catalog_back) { showPaired(peer) }
        val themeColor = ColorStateList.valueOf(color(R.color.remote_accent_soft))
        showRows(workspaces) { workspace ->
            catalogRow(workspace.title.ifBlank { getString(R.string.workspace_untitled) }, themeColor) {
                loadSessions(peer, workspace) { showWorkspaceList(peer, workspaces) }
            }
        }
    }

    private fun loadSessions(peer: LinkPeerGrant, workspace: RemoteWorkspace, back: () -> Unit) {
        loadCatalog(peer, back, { it.listSessions(workspace) }) { sessions ->
            showSessionList(peer, workspace, sessions, back)
        }
    }

    private fun showSessionList(peer: LinkPeerGrant, workspace: RemoteWorkspace, sessions: List<RemoteSession>, back: () -> Unit) {
        val workspaceName = workspace.title.ifBlank { getString(R.string.workspace_untitled) }
        show(R.string.session_catalog_title, R.string.session_catalog_empty)
        instruction.text = getString(
            if (sessions.isEmpty()) R.string.session_catalog_empty else R.string.session_catalog_detail,
            workspaceName,
        )
        secondaryAction(R.string.catalog_back, back)
        val themeColor = ColorStateList.valueOf(color(R.color.remote_accent_soft))
        showRows(sessions) { session ->
            val title = session.title.ifBlank { getString(R.string.session_untitled) }
            catalogRow(if (session.running) getString(R.string.session_running, title) else title, themeColor) {
                loadHistory(peer, workspace, session, null) { showSessionList(peer, workspace, sessions, back) }
            }
        }
    }

    private fun catalogRow(title: String, tint: ColorStateList, open: () -> Unit) = MaterialButton(this).apply {
        text = title
        isAllCaps = false
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        backgroundTintList = tint
        setTextColor(color(R.color.remote_text))
        setOnClickListener { open() }
    }

    private fun loadHistory(
        peer: LinkPeerGrant,
        workspace: RemoteWorkspace,
        session: RemoteSession,
        boundary: HistoryBoundary?,
        back: () -> Unit,
    ) {
        loadCatalog(peer, back, { it.history(workspace, session, boundary) }) { page ->
            showHistory(peer, workspace, session, page, boundary != null, back)
        }
    }

    private fun showHistory(
        peer: LinkPeerGrant,
        workspace: RemoteWorkspace,
        session: RemoteSession,
        page: RemoteHistoryPage,
        earlier: Boolean,
        back: () -> Unit,
    ) {
        show(R.string.history_title, R.string.history_session)
        instruction.text = getString(R.string.history_session, session.title.ifBlank { getString(R.string.session_untitled) })
        secondaryAction(R.string.history_back, back)
        catalog.visibility = View.VISIBLE
        if (!earlier) {
            catalog.addView(pageButton(R.string.history_live) {
                showLiveSession(peer, workspace, session, back)
            }.apply { id = R.id.history_live_button }, margin(4))
        }
        if (page.older != null) {
            catalog.addView(pageButton(R.string.history_older) {
                loadHistory(peer, workspace, session, page.older, back)
            }.apply { id = R.id.history_older_button }, margin(4))
        }
        if (earlier) {
            catalog.addView(pageButton(R.string.history_latest) {
                loadHistory(peer, workspace, session, null, back)
            }, margin(4))
        }
        if (page.messages.isEmpty()) {
            catalog.addView(label(getString(R.string.history_empty), 15f), margin(8))
        }
        page.messages.forEach { catalog.addView(historyRow(it), margin(10)) }
    }

    private fun showLiveSession(peer: LinkPeerGrant, workspace: RemoteWorkspace, session: RemoteSession, back: () -> Unit) {
        val title = session.title.ifBlank { getString(R.string.session_untitled) }
        show(R.string.live_title, R.string.live_connecting)
        instruction.text = getString(R.string.live_connecting, title)
        val leave = {
            stopLiveSession()
            back()
        }
        exitLive = leave
        liveBack.isEnabled = true
        secondaryAction(R.string.history_back, leave)
        catalog.visibility = View.VISIBLE
        composerSlot.removeAllViews()
        val composer = LiveComposer(this)
        composerSlot.addView(composer)
        composerSlot.visibility = View.VISIBLE

        val request = ++generation
        val pending = AtomicReference<(() -> Unit)?>(null)
        fun publish(render: () -> Unit) {
            if (pending.getAndSet(render) == null) runOnUiThread {
                val latest = pending.getAndSet(null)
                if (generation == request && !isDestroyed) latest?.invoke()
            }
        }
        val client = pairingClient
        operation = WORKER.submit {
            val result = runCatching {
                val identity = AndroidLinkIdentityStore().loadExisting() ?: throw LinkIdentityException()
                var failures = 0
                while (!Thread.currentThread().isInterrupted) {
                    var openedAt = 0L
                    try {
                        client.resume(identity, peer).use { channel ->
                            AndroidLinkCatalog(channel, store::forget).follow(
                                workspace, session,
                                onWriteResult = { action, accepted ->
                                    runOnUiThread {
                                        if (generation == request && !isDestroyed) composer.complete(action, accepted)
                                    }
                                },
                            ) { writes, messages ->
                                if (openedAt == 0L) openedAt = android.os.SystemClock.elapsedRealtime()
                                publish {
                                    composer.connect(writes)
                                    renderLiveMessages(title, messages)
                                }
                            }
                        }
                    } catch (error: Exception) {
                        if (Thread.currentThread().isInterrupted) break
                        if (openedAt != 0L && android.os.SystemClock.elapsedRealtime() - openedAt >= 10_000L) failures = 0
                        if (!canReconnect(error) || failures >= 3) throw error
                        publish {
                            composer.connect(null)
                            instruction.text = getString(R.string.live_reconnecting, title)
                            catalog.removeAllViews()
                        }
                        Thread.sleep(500L shl failures++)
                    }
                }
            }
            result.onFailure { error ->
                runOnUiThread { if (generation == request && !isDestroyed) composer.connect(null) }
                publish {
                    stopLiveSession()
                    if (error is CatalogFailure && error.code == "unconfirmed") {
                        show(R.string.live_title, R.string.live_uncertain)
                        val leaveNotice = {
                            exitLive = null
                            liveBack.isEnabled = false
                            back()
                        }
                        exitLive = leaveNotice
                        liveBack.isEnabled = true
                        primaryAction(R.string.live_check_history) {
                            exitLive = null
                            liveBack.isEnabled = false
                            loadHistory(peer, workspace, session, null, back)
                        }
                        secondaryAction(R.string.history_back, leaveNotice)
                    } else {
                        showCatalogError(error, back) { showLiveSession(peer, workspace, session, back) }
                    }
                }
            }
        }
    }

    private fun renderLiveMessages(title: String, messages: List<RemoteHistoryMessage>) {
        val followBottom = !scroll.canScrollVertically(1)
        val request = generation
        instruction.text = getString(R.string.live_connected, title)
        catalog.removeAllViews()
        if (messages.isEmpty()) catalog.addView(label(getString(R.string.history_empty), 15f), margin(8))
        messages.forEach { catalog.addView(historyRow(it), margin(10)) }
        if (followBottom) scroll.post {
            if (generation == request) scroll.scrollTo(0, scroll.getChildAt(0).height)
        }
    }

    private fun canReconnect(error: Exception): Boolean = when (error) {
        is CatalogFailure -> error.code in setOf("offline", "sequence-gap")
        is PairingFailure -> error.failureCode == "connection-failed"
        is IOException -> true
        else -> false
    }

    private fun stopLiveSession() {
        exitLive = null
        liveBack.isEnabled = false
        cancelOperation()
    }

    override fun onStop() {
        exitLive?.invoke()
        super.onStop()
    }

    private fun historyRow(message: RemoteHistoryMessage): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(color(if (message.fromUser) R.color.remote_accent_soft else R.color.remote_background))
        }
        setPadding(dp(12), dp(10), dp(12), dp(12))
        addView(label(getString(if (message.fromUser) R.string.history_user else R.string.history_assistant), 14f, heading = true))
        addView(label(message.text, 16f).apply {
            id = R.id.history_message_body
            setTextColor(color(R.color.remote_text))
            setTextIsSelectable(true)
            setLineSpacing(dp(3).toFloat(), 1f)
        }, margin(4))
        if (message.shortened) addView(label(getString(R.string.history_shortened), 14f), margin(6))
    }

    private fun <T> showRows(items: List<T>, row: (T) -> View) {
        if (items.isEmpty()) return
        catalog.visibility = View.VISIBLE
        fun renderPage(start: Int) {
            catalog.removeAllViews()
            val end = minOf(start + 30, items.size)
            for (index in start until end) catalog.addView(row(items[index]), margin(4))
            if (start > 0) catalog.addView(pageButton(R.string.catalog_previous) { renderPage(start - 30) }, margin(4))
            if (end < items.size) catalog.addView(pageButton(R.string.catalog_next) { renderPage(end) }, margin(4))
            if (start != 0 || items.size > end) catalog.requestRectangleOnScreen(
                android.graphics.Rect(0, 0, catalog.width, dp(60)),
            )
        }
        renderPage(0)
    }

    private fun pageButton(title: Int, action: () -> Unit) = MaterialButton(this).apply {
        setText(title)
        setOnClickListener { action() }
    }

    private fun <T> loadCatalog(
        peer: LinkPeerGrant,
        back: () -> Unit,
        read: (AndroidLinkCatalog) -> T,
        render: (T) -> Unit,
    ) {
        show(R.string.catalog_reading, R.string.pairing_loading_detail)
        instruction.text = getString(R.string.catalog_reading_detail, peer.name)
        secondaryAction(R.string.pairing_cancel) {
            cancelOperation()
            back()
        }
        val client = pairingClient
        runOperation({
            val identity = AndroidLinkIdentityStore().loadExisting() ?: throw LinkIdentityException()
            client.resume(identity, peer).use { channel -> read(AndroidLinkCatalog(channel, store::forget)) }
        }) { result ->
            result.onSuccess(render).onFailure { error -> showCatalogError(error, back) { loadCatalog(peer, back, read, render) } }
        }
    }

    private fun showCatalogError(error: Throwable, back: () -> Unit, retry: () -> Unit) {
        when {
            error is CatalogFailure && error.code == "revoked" -> showInvitation(R.string.catalog_revoked)
            error is LinkPeerStoreException -> showStoreError()
            error is LinkIdentityException || error is LinkTlsException && error.failureCode.endsWith("-mismatch") -> {
                show(R.string.catalog_unavailable, R.string.catalog_identity_changed)
                primaryAction(R.string.pairing_forget, ::confirmForget)
                secondaryAction(R.string.catalog_back, back)
            }
            else -> {
                val detail = if (error is CatalogFailure && error.code == "forbidden") R.string.catalog_forbidden
                    else R.string.catalog_retry_detail
                show(R.string.catalog_unavailable, detail)
                primaryAction(R.string.catalog_retry, retry)
                secondaryAction(R.string.catalog_back, back)
            }
        }
    }

    private fun showStoreError() {
        show(R.string.pairing_unavailable, R.string.pairing_read_failed)
        primaryAction(R.string.pairing_forget, ::confirmForget)
    }

    private fun confirmForget() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.pairing_forget)
            .setMessage(R.string.pairing_forget_detail)
            .setNegativeButton(R.string.pairing_cancel, null)
            .setPositiveButton(R.string.pairing_forget) { _, _ ->
                show(R.string.pairing_loading, R.string.pairing_loading_detail)
                runOperation({ store.forget() }) { result ->
                    result.onSuccess { showInvitation() }.onFailure { showStoreError() }
                }
            }.show()
    }

    private fun show(title: Int, detail: Int) {
        status.setText(title)
        instruction.setText(detail)
        invitation.visibility = View.GONE
        primary.visibility = View.GONE
        secondary.visibility = View.GONE
        composerSlot.visibility = View.GONE
        composerSlot.removeAllViews()
        catalog.visibility = View.GONE
        catalog.removeAllViews()
    }

    private fun secondaryAction(text: Int, action: () -> Unit) {
        secondary.visibility = View.VISIBLE
        secondary.setText(text)
        secondary.setOnClickListener { action() }
    }

    private fun primaryAction(text: Int, action: () -> Unit) {
        primary.visibility = View.VISIBLE
        primary.setText(text)
        primary.setOnClickListener { action() }
    }

    private fun <T> runOperation(action: () -> T, render: (Result<T>) -> Unit) {
        val request = ++generation
        operation = WORKER.submit {
            val result = runCatching(action)
            runOnUiThread {
                if (generation == request && !isDestroyed) {
                    operation = null
                    render(result)
                }
            }
        }
    }

    private fun cancelOperation() {
        generation++
        operation?.cancel(true)
        operation = null
    }

    override fun onDestroy() {
        cancelOperation()
        super.onDestroy()
    }

    private fun label(value: String, size: Float, heading: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color(if (heading) R.color.remote_text else R.color.remote_muted))
        if (heading) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    private fun color(id: Int): Int = ContextCompat.getColor(this, id)
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun margin(top: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(top) }

    private companion object {
        val WORKER = Executors.newSingleThreadExecutor()
    }
}
