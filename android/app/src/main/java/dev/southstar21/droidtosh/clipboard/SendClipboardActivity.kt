package dev.southstar21.droidtosh.clipboard

import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.southstar21.droidtosh.transport.ConnectionService
import dev.southstar21.droidtosh.transport.ConnectionState
import dev.southstar21.droidtosh.transport.TransportHub
import dev.southstar21.droidtosh.ui.theme.DroidIcons
import dev.southstar21.droidtosh.ui.theme.DroidtoshTheme

/**
 * "Send clipboard": Android only lets the focused app read the clipboard, so this screen opens for a
 * moment as a small card that springs in, shows the send, and shrinks away. It runs in a task of its
 * own (see the manifest), so closing it returns to the app the user was in.
 */
class SendClipboardActivity : ComponentActivity() {
    private sealed interface Phase {
        data object Opening : Phase
        data object Sending : Phase
        data class Done(val result: Result) : Phase
        data object Closing : Phase
    }

    enum class Result { SENT_TEXT, SENT_IMAGE, QUEUED, NOTHING, NOT_CONNECTED }

    private val phase = mutableStateOf<Phase>(Phase.Opening)
    private var dispatched = false
    private val handler = Handler(Looper.getMainLooper())

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Transparent status and navigation bars: the dim runs under the gesture handle instead of
        // stopping at a solid bar.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // The card animates itself; no window slide on top of it.
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        setContent {
            DroidtoshTheme {
                SendCard(
                    phase = phase.value,
                    macName = macName(),
                    onDismiss = ::close,
                )
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || dispatched) return
        // The clipboard is readable only now that this window has focus.
        dispatched = true
        phase.value = Phase.Sending
        val result = send()
        handler.postDelayed({
            if (phase.value == Phase.Sending) phase.value = Phase.Done(result)
        }, SENDING_MS)
        handler.postDelayed(::close, SENDING_MS + RESULT_MS)
    }

    private fun send(): Result {
        val description = getSystemService(ClipboardManager::class.java).primaryClipDescription
        val isImage = description?.hasMimeType("image/*") == true &&
            !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)
        val connected = TransportHub.isConnected.value
        val manager = ClipboardSyncManager(applicationContext, isEnabled = { true })
        if (!manager.sendCurrentClipboard()) return Result.NOTHING
        return when {
            connected && isImage -> Result.SENT_IMAGE
            connected -> Result.SENT_TEXT
            // Text waits in the outbox for the next session; an image does not.
            isImage -> Result.NOT_CONNECTED
            else -> Result.QUEUED
        }
    }

    private fun close() {
        if (phase.value == Phase.Closing) return
        phase.value = Phase.Closing
        // Finish once the card has shrunk away.
        handler.postDelayed(::finish, CLOSE_MS)
    }

    private fun macName(): String =
        (ConnectionService.state.value as? ConnectionState.Connected)?.macName?.takeIf { it.isNotBlank() } ?: "your Mac"

    companion object {
        private const val SENDING_MS = 550L
        private const val RESULT_MS = 1_100L
        private const val CLOSE_MS = 220L

        /** From focus to finish, for tests. */
        internal const val TOTAL_MS = SENDING_MS + RESULT_MS + CLOSE_MS

        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
        @Composable
        private fun SendCard(
            phase: Phase,
            macName: String,
            onDismiss: () -> Unit,
        ) {
            val visible = phase != Phase.Opening && phase != Phase.Closing
            val spatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
            val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
            val scale by animateFloatAsState(if (visible) 1f else 0.82f, spatial, label = "scale")
            val alpha by animateFloatAsState(if (visible) 1f else 0f, effects, label = "alpha")
            val done = phase as? Phase.Done
            // The shape turns a little when the result lands, the expressive "pop".
            val turn by animateFloatAsState(if (done != null) 45f else 0f, spatial, label = "turn")

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.32f * alpha))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier
                        .widthIn(min = 240.dp, max = 300.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            this.alpha = alpha
                        },
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .graphicsLayer { rotationZ = turn }
                                .clip(MaterialShapes.Cookie9Sided.toShape())
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            AnimatedContent(
                                targetState = done?.result,
                                transitionSpec = {
                                    (scaleIn(spatial, initialScale = 0.4f) + fadeIn(effects))
                                        .togetherWith(scaleOut(spatial, targetScale = 0.4f) + fadeOut(effects))
                                },
                                label = "icon",
                            ) { result ->
                                Box(
                                    modifier = Modifier.graphicsLayer { rotationZ = -turn },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    when (result) {
                                        null -> LoadingIndicator(
                                            modifier = Modifier.size(44.dp),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                        Result.SENT_TEXT, Result.SENT_IMAGE, Result.QUEUED -> Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(36.dp),
                                        )
                                        Result.NOTHING, Result.NOT_CONNECTED -> Icon(
                                            DroidIcons.Clipboard,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(32.dp),
                                        )
                                    }
                                }
                            }
                        }
                        AnimatedContent(
                            targetState = done?.result,
                            transitionSpec = { fadeIn(effects).togetherWith(fadeOut(effects)) },
                            label = "text",
                        ) { result ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = title(result, macName),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                detail(result)?.let {
                                    Text(
                                        text = it,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun title(result: Result?, macName: String): String = when (result) {
            null -> "Sending clipboard"
            Result.SENT_TEXT, Result.SENT_IMAGE -> "Sent to $macName"
            Result.QUEUED -> "Will send when connected"
            Result.NOTHING -> "Nothing to send"
            Result.NOT_CONNECTED -> "Not connected"
        }

        private fun detail(result: Result?): String? = when (result) {
            null -> null
            Result.SENT_TEXT -> "Text copied on the Mac"
            Result.SENT_IMAGE -> "Image copied on the Mac"
            Result.QUEUED -> "The text goes to the Mac when it reconnects"
            Result.NOTHING -> "The clipboard is empty, or holds something private"
            Result.NOT_CONNECTED -> "Images can only be sent while the Mac is connected"
        }
    }
}
