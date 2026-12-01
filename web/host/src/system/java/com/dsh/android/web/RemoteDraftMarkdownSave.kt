package com.dsh.android.web

import android.app.AlertDialog
import android.view.View
import android.webkit.JsPromptResult
import android.webkit.WebView
import java.net.URI
import java.util.Locale
import java.util.UUID

/** System-only bridge through the browser's origin-bearing JavaScript dialog channel. */
internal class RemoteDraftMarkdownSave(
    private val engineUrl: () -> String?,
    private val onSave: (DownloadStream) -> Unit,
) {
    private var pending: AlertDialog? = null
    private var nonce: String? = null

    fun offer(view: WebView, sourceUrl: String?) {
        if (!isTrusted(view, sourceUrl)) return
        val token = UUID.randomUUID().toString()
        nonce = token
        view.evaluateJavascript(
            "if (window === window.top && location.origin === 'http://127.0.0.1:${localPort(sourceUrl)}') " +
                "window.__DSH_REMOTE_DRAFT_MARKDOWN_SAVE_V1__ = '$token';",
            null,
        )
    }

    fun show(view: WebView, sourceUrl: String?, message: String, text: String?, result: JsPromptResult) {
        val token = nonce
        if (token == null || message != "$messagePrefix$token" || pending != null ||
            !view.hasWindowFocus() || !isTrusted(view, sourceUrl)
        ) {
            result.cancel()
            return
        }
        val body = markdownBytes(text)
        if (body == null) {
            result.cancel()
            return
        }

        var answered = false
        fun answer(save: Boolean) {
            if (answered) return
            answered = true
            val accepted = save && nonce == token && isTrusted(view, sourceUrl) && runCatching {
                onSave(DownloadStream(logSource, filename, body.inputStream()))
            }.isSuccess
            if (accepted) result.confirm("accepted") else result.cancel()
        }

        val chinese = Locale.getDefault().language == "zh"
        val dialog = AlertDialog.Builder(view.context)
            .setTitle(if (chinese) "保存会话日志" else "Save session log")
            .setMessage(if (chinese) "保存 $filename。同名文件将被替换。" else
                "Save $filename. This replaces any file with the same name.")
            .setNegativeButton(android.R.string.cancel) { _, _ -> answer(false) }
            .setPositiveButton(if (chinese) "保存" else "Save") { _, _ -> answer(true) }
            .create()
        dialog.setOnDismissListener {
            if (pending === dialog) pending = null
            answer(false)
        }
        pending = dialog
        runCatching { dialog.show() }.onFailure {
            pending = null
            answer(false)
        }
    }

    fun dismiss() {
        nonce = null
        val dialog = pending
        pending = null
        dialog?.dismiss()
    }

    private fun isTrusted(view: WebView, sourceUrl: String?): Boolean {
        val port = localPort(engineUrl()) ?: return false
        return view.isAttachedToWindow && view.windowVisibility == View.VISIBLE &&
            localPort(view.url) == port && localPort(sourceUrl) == port
    }

    companion object {
        const val messagePrefix = "DSHAndroid.saveRemoteDraftMarkdown:v1:"
        private const val logSource = "remote-draft-markdown"
        private const val filename = "DSH-session-log.md"
        private const val header = "# DSH Session Log\n"
        private const val maxBytes = 2 * 1024 * 1024

        private fun localPort(url: String?): Int? {
            if (url == null) return null
            val origin = runCatching { URI(url) }.getOrNull() ?: return null
            if (origin.scheme != "http" || origin.host != "127.0.0.1" ||
                origin.rawUserInfo != null || origin.port !in 1..65535
            ) return null
            return origin.port
        }

        private fun markdownBytes(text: String?): ByteArray? {
            if (text == null || text.length > maxBytes || !text.startsWith(header)) return null
            // Every UTF-16 code unit needs at least one byte when encoded as UTF-8.
            // The second check enforces the byte bound for multibyte text as well.
            return text.toByteArray(Charsets.UTF_8).takeIf { it.size <= maxBytes }
        }
    }
}
