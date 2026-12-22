package dev.southstar21.droidtosh.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Asks for permissions. Once the user has refused one for good Android answers "denied" without showing
 * anything, so the button would do nothing: then the app's system settings open instead.
 */
@Composable
fun rememberPermissionRequest(onResult: () -> Unit): (Array<String>) -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        onResult()
        val activity = context.findActivity() ?: return@rememberLauncherForActivityResult
        val refusals = PermissionRefusals(context)
        val denied = results.filterValues { granted -> !granted }.keys
        // Not lazily: every denied permission has to be recorded.
        val blocked = denied.map { refusals.blocked(it, activity.shouldShowRequestPermissionRationale(it)) }
        if (results.isNotEmpty() && denied.size == results.size && blocked.all { it }) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            )
        }
    }
    return remember(launcher) { { permissions -> launcher.launch(permissions) } }
}

/**
 * Tells a refusal for good from a dismissed prompt: Android offers no rationale for either, but it did
 * after the first refusal. The refusal that turns it final doesn't count yet, since its prompt was on
 * screen a moment ago.
 */
internal class PermissionRefusals(context: Context) {
    private val preferences = context.getSharedPreferences("droidtosh_permissions", Context.MODE_PRIVATE)

    /** Call after a denial, with whether Android now offers a rationale; true when no prompt was shown. */
    fun blocked(permission: String, rationale: Boolean): Boolean {
        val before = preferences.getInt(permission, NONE)
        val now = when {
            rationale -> REFUSED_ONCE
            before == NONE -> NONE
            else -> FINAL
        }
        preferences.edit().putInt(permission, now).apply()
        return now == FINAL && before == FINAL
    }

    private companion object {
        const val NONE = 0
        const val REFUSED_ONCE = 1
        const val FINAL = 2
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
