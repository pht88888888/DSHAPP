package cloud.jiuling.remote

import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import cloud.jiuling.remote.link.LiveSessionWrites
import cloud.jiuling.remote.link.SessionWrite
import com.google.android.material.button.MaterialButton

internal class LiveComposer(context: Context) : LinearLayout(context) {
    private var writes: LiveSessionWrites? = null
    var pending = false
        private set

    private val draft = EditText(context).apply {
        id = R.id.live_draft
        setHint(R.string.live_draft)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        minLines = 2
        maxLines = 5
        filters = arrayOf(InputFilter.LengthFilter(32 * 1024))
    }
    private val notice = TextView(context).apply {
        id = R.id.live_write_notice
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
    private val send = MaterialButton(context).apply {
        id = R.id.live_send
        setText(R.string.live_send)
        setOnClickListener { submit(SessionWrite.SEND) }
    }
    private val cancel = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        id = R.id.live_cancel
        setText(R.string.live_cancel)
        setOnClickListener { submit(SessionWrite.CANCEL) }
    }

    init {
        orientation = VERTICAL
        addView(draft)
        addView(notice)
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            addView(send, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(cancel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * resources.displayMetrics.density).toInt()
            })
        })
        draft.doAfterTextChanged { updateControls() }
        updateControls()
    }

    fun connect(channel: LiveSessionWrites?) {
        writes = channel
        updateControls()
    }

    fun complete(action: SessionWrite, accepted: Boolean) {
        pending = false
        if (accepted && action == SessionWrite.SEND) draft.text.clear()
        feedback(when {
            !accepted -> R.string.live_write_rejected
            action == SessionWrite.SEND -> R.string.live_send_accepted
            else -> R.string.live_cancel_accepted
        })
        updateControls()
    }

    private fun submit(action: SessionWrite) {
        if (pending) return
        val text = if (action == SessionWrite.SEND) draft.text.toString() else null
        if (writes?.submit(action, text) != true) return
        pending = true
        feedback(if (action == SessionWrite.SEND) R.string.live_sending else R.string.live_cancelling)
        updateControls()
    }

    private fun updateControls() {
        draft.isEnabled = !pending
        send.isEnabled = writes != null && !pending && draft.text.isNotBlank()
        cancel.isEnabled = writes != null && !pending
    }

    private fun feedback(message: Int) {
        notice.setText(message)
        notice.visibility = View.VISIBLE
    }
}
