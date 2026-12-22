package dev.southstar21.droidtosh.clipboard

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import dev.southstar21.droidtosh.R
import dev.southstar21.droidtosh.files.ShareUriFilter
import dev.southstar21.droidtosh.link.LinkPolicy
import dev.southstar21.droidtosh.link.Links
import dev.southstar21.droidtosh.sharing.ShareTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SendToMacActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_SEND) {
            handleSend(intent)
            ShareTarget.reportUsed(this, intent)
        }
        finish()
    }

    private fun handleSend(intent: Intent) {
        val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        val text = if (uri == null) intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotEmpty() } else null
        // A single shared link goes to the Mac as a tap-to-open link. That never touches the Mac's
        // clipboard, so it works with clipboard sync switched off; the switch below only guards text and images.
        val link = text?.let(LinkPolicy::singleWebUrl)
        if (link != null && Links.send(link)) {
            Toast.makeText(applicationContext, R.string.share_link_sent, Toast.LENGTH_SHORT).show()
            return
        }
        // Another app can start this exported activity, so the clipboard-sync switch applies here too.
        if (!ClipboardPreference.isEnabled(applicationContext)) {
            Toast.makeText(
                applicationContext,
                if (link != null) R.string.share_link_failed else R.string.share_clipboard_off,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        val manager = ClipboardSyncManager(applicationContext, isEnabled = { true })
        if (uri != null) {
            if (!ShareUriFilter.isAllowed(uri, packageName)) return report(ClipboardSendResult.UNREADABLE)
            val sending = manager.sendSharedImage(uri)
            // Outlives this activity, which closes at once.
            CoroutineScope(Dispatchers.Main).launch { report(sending.await()) }
        } else if (text != null) {
            report(manager.sendSharedText(text))
        }
    }

    private fun report(result: ClipboardSendResult) {
        val message = when (result) {
            ClipboardSendResult.SENT_TEXT -> R.string.share_text_sent
            ClipboardSendResult.SENT_IMAGE -> R.string.share_image_sent
            ClipboardSendResult.QUEUED -> R.string.share_text_queued
            ClipboardSendResult.TOO_LARGE -> R.string.share_too_large
            ClipboardSendResult.UNREADABLE, ClipboardSendResult.NOTHING -> R.string.share_unreadable
            ClipboardSendResult.NOT_CONNECTED -> R.string.share_not_connected
        }
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }
}
