package fyi.morsel.ui.sync

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import fyi.morsel.R
import fyi.morsel.data.sync.WebDavOAuthErrorKind

enum class WebDavAuthStage {
    URL_ONLY,
    OAUTH_PENDING,
    BASIC_CREDENTIALS
}

internal fun launchWebDavOAuthBrowser(context: Context, authorizationUrl: String): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, authorizationUrl.toUri()).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

@Composable
internal fun LaunchOAuthBrowserEffect(url: String?, nonce: Int, onLaunched: () -> Unit, onNoBrowser: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(url, nonce) {
        if (url != null) {
            onLaunched()
            if (!launchWebDavOAuthBrowser(context, url)) {
                onNoBrowser()
            }
        }
    }
}

@StringRes
internal fun SyncSetupError.toStringRes(): Int = when (this) {
    SyncSetupError.HTTPS_REQUIRED -> R.string.sync_setup_error_https_required
    SyncSetupError.INVALID_URL -> R.string.sync_setup_error_invalid_url
    SyncSetupError.EMBEDDED_CREDENTIALS -> R.string.sync_setup_error_embedded_credentials
    SyncSetupError.CERTIFICATE_ERROR -> R.string.sync_setup_error_certificate
    SyncSetupError.AUTH_FAILED -> R.string.sync_setup_error_auth
    SyncSetupError.NOT_FOUND -> R.string.sync_setup_error_not_found
    SyncSetupError.READ_ONLY -> R.string.sync_setup_error_read_only
    SyncSetupError.REDIRECT_REJECTED -> R.string.sync_setup_error_redirect
    SyncSetupError.NETWORK_ERROR -> R.string.sync_setup_error_network
    SyncSetupError.SERVER_ERROR -> R.string.sync_setup_error_server
    SyncSetupError.CREATE_FAILED -> R.string.sync_setup_error_create_failed
    SyncSetupError.OAUTH_CANCELLED -> R.string.sync_setup_error_oauth_cancelled
    SyncSetupError.OAUTH_FAILED -> R.string.sync_setup_error_oauth_failed
    SyncSetupError.OAUTH_NO_BROWSER -> R.string.sync_setup_error_oauth_no_browser
    SyncSetupError.OAUTH_RATE_LIMITED -> R.string.sync_setup_error_oauth_rate_limited
}

internal fun WebDavOAuthErrorKind.toSetupError(): SyncSetupError = when (this) {
    WebDavOAuthErrorKind.ACCESS_DENIED -> SyncSetupError.OAUTH_CANCELLED

    WebDavOAuthErrorKind.RATE_LIMITED -> SyncSetupError.OAUTH_RATE_LIMITED

    WebDavOAuthErrorKind.CERTIFICATE_ERROR -> SyncSetupError.CERTIFICATE_ERROR

    WebDavOAuthErrorKind.NETWORK_ERROR -> SyncSetupError.NETWORK_ERROR

    WebDavOAuthErrorKind.SERVER_ERROR -> SyncSetupError.SERVER_ERROR

    WebDavOAuthErrorKind.INVALID_STATE,
    WebDavOAuthErrorKind.ISSUER_MISMATCH,
    WebDavOAuthErrorKind.INVALID_GRANT,
    WebDavOAuthErrorKind.REGISTRATION_FAILED,
    WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED -> SyncSetupError.OAUTH_FAILED
}
