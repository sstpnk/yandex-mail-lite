package tech.stpnk.yamail

import android.content.Context
import android.view.View
import android.widget.TextView

class MailStatusView(context: Context) : TextView(context) {
    override fun setText(text: CharSequence?, type: BufferType?) {
        super.setText(text, type)
        visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
    }
}
