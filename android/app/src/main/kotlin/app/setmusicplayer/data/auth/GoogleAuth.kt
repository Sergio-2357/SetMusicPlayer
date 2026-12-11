package app.setmusicplayer.data.auth

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.setmusicplayer.data.drive.SignInRequiredException
import app.setmusicplayer.data.drive.TokenSource
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Drive access through Google Identity's AuthorizationClient (SYNC §8). Play
 * services remembers the grant and caches tokens, so background syncs get a
 * token without any UI; only the first sign-in (or a revoked grant) needs the
 * account picker, which only an activity can show.
 */
class GoogleAuth(context: Context) : TokenSource {
    private val context = context.applicationContext
    private val client get() = Identity.getAuthorizationClient(context)
    private val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_FILE))).build()

    /** Result of [authorize]: either a token, or a screen the user must go through. */
    sealed interface Outcome {
        data class Granted(val token: String) : Outcome

        data class NeedsUser(val intent: PendingIntent) : Outcome
    }

    suspend fun authorize(): Outcome {
        val result = client.authorize(request).await()
        val token = result.accessToken
        return when {
            token != null -> Outcome.Granted(token)
            result.hasResolution() -> Outcome.NeedsUser(result.pendingIntent!!)
            else -> throw SignInRequiredException()
        }
    }

    /** Reads the answer of the account picker started from [Outcome.NeedsUser]. */
    fun resultFrom(data: Intent?): AuthorizationResult = client.getAuthorizationResultFromIntent(data)

    override suspend fun token(): String = when (val outcome = authorize()) {
        is Outcome.Granted -> outcome.token
        is Outcome.NeedsUser -> throw SignInRequiredException()
    }

    override suspend fun invalidate(token: String) = withContext(Dispatchers.IO) {
        runCatching { GoogleAuthUtil.clearToken(context, token) }
        Unit
    }

    /** Forgets the grant on this phone (sign-out). */
    suspend fun revoke(token: String?) {
        token?.let { invalidate(it) }
    }

    companion object {
        const val DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
    }
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
