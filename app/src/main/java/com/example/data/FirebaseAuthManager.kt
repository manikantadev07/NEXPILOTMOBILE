package com.example.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.example.R
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Single source of truth for Firebase Authentication in NexPilot Mobile.
 * Supports Google Sign-In (Credential Manager), Apple Sign-In (OAuthProvider),
 * Email/Password Sign In & Sign Up, Sign Out, and fresh Firebase ID token retrieval
 * for authenticating requests to the Supabase Edge Function (`nexpilot-mobile-agent`).
 */
enum class FirebaseTokenErrorCode {
    AUTH_REQUIRED,
    INVALID_TOKEN,
    NETWORK_ERROR,
}

class FirebaseTokenException(
    val code: FirebaseTokenErrorCode,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

object FirebaseAuthManager {

    private const val TAG = "FirebaseAuthManager"

    val auth: FirebaseAuth
        get() = FirebaseAuth.getInstance()

    val currentUser: FirebaseUser?
        get() = auth.currentUser

    /** Non-secret Firebase project ID used for auth diagnostics. */
    fun currentProjectId(): String? = runCatching { auth.app.options.projectId }.getOrNull()

    /**
     * Returns the signed-in user's fresh Firebase ID token for `X-Firebase-Token`.
     * Throws [FirebaseTokenException] distinguishing missing sign-in, invalid/expired token,
     * and transient network issues. Never logs token values.
     */
    suspend fun getFirebaseIdToken(forceRefresh: Boolean = false): String {
        val user = auth.currentUser
            ?: throw FirebaseTokenException(
                code = FirebaseTokenErrorCode.AUTH_REQUIRED,
                message = "Please sign in with Firebase Authentication first.",
            )
        val result = try {
            user.getIdToken(forceRefresh).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            val isNetwork = msg.contains("network", ignoreCase = true) ||
                msg.contains("timeout", ignoreCase = true) ||
                msg.contains("unavailable", ignoreCase = true) ||
                (e is FirebaseAuthException && e.errorCode == "ERROR_NETWORK_REQUEST_FAILED")
            if (isNetwork) {
                throw FirebaseTokenException(
                    code = FirebaseTokenErrorCode.NETWORK_ERROR,
                    message = "Unable to refresh session due to a network issue.",
                    cause = e,
                )
            }
            throw FirebaseTokenException(
                code = FirebaseTokenErrorCode.INVALID_TOKEN,
                message = "Session expired. Please sign in again.",
                cause = e,
            )
        }
        val token = result.token
        if (token.isNullOrBlank()) {
            throw FirebaseTokenException(
                code = FirebaseTokenErrorCode.INVALID_TOKEN,
                message = "Unable to retrieve a valid Firebase ID token.",
            )
        }
        return token
    }

    suspend fun signInWithEmail(email: String, password: String): Result<FirebaseUser> {
        return try {
            val res = auth.signInWithEmailAndPassword(email.trim(), password).await()
            val user = res.user
                ?: return Result.failure(IllegalStateException("Sign in failed. Please try again."))
            Result.success(user)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Email sign-in failed: ${e.message}", e)
            Result.failure(IllegalStateException(mapAuthError(e, isSignUp = false)))
        }
    }

    suspend fun signUpWithEmail(email: String, password: String): Result<FirebaseUser> {
        return try {
            val res = auth.createUserWithEmailAndPassword(email.trim(), password).await()
            val user = res.user
                ?: return Result.failure(IllegalStateException("Sign up failed. Please try again."))
            Result.success(user)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Email sign-up failed: ${e.message}", e)
            Result.failure(IllegalStateException(mapAuthError(e, isSignUp = true)))
        }
    }

    fun launchGoogleSignIn(
        context: Context,
        credentialManager: CredentialManager,
        scope: CoroutineScope,
        onSuccess: () -> Unit,
        onCancelled: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val activity = context.findActivity() ?: run {
            onError("Unable to launch Google Sign-In without an Activity context.")
            return
        }
        val clientId = try {
            context.getString(R.string.default_web_client_id)
        } catch (_: Exception) {
            onError("Google Sign-In configuration missing: default_web_client_id not found.")
            return
        }
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        scope.launch {
            try {
                val credential = credentialManager.getCredential(activity, request).credential
                if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
                    auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
                    onSuccess()
                } else {
                    onError("Unexpected credential type received.")
                }
            } catch (e: GetCredentialCancellationException) {
                Log.w(TAG, "Google Sign-In cancelled: ${e.message}")
                onCancelled()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Google Sign-In failed", e)
                onError(e.localizedMessage ?: "Google Sign-In failed. Please try again.")
            }
        }
    }

    fun launchAppleSignIn(
        context: Context,
        notConfiguredMessage: String,
        onSuccess: () -> Unit,
        onCancelled: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val activity = context.findActivity() ?: run {
            onError(notConfiguredMessage)
            return
        }
        try {
            val provider = OAuthProvider.newBuilder("apple.com").apply {
                scopes = listOf("email", "name")
            }.build()
            val pending = auth.pendingAuthResult
            val task = pending ?: auth.startActivityForSignInWithProvider(activity, provider)
            task.addOnSuccessListener {
                onSuccess()
            }.addOnFailureListener { e ->
                val msg = e.message.orEmpty()
                Log.w(TAG, "Apple Sign-In failed: $msg", e)
                when {
                    msg.contains("cancel", ignoreCase = true) ||
                        msg.contains("closed", ignoreCase = true) -> onCancelled()

                    else -> onError(notConfiguredMessage)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Apple Sign-In unavailable: ${e.message}", e)
            onError(notConfiguredMessage)
        }
    }

    suspend fun signOut(
        credentialManager: CredentialManager,
        onSignedOut: () -> Unit = {},
    ) {
        withContext(NonCancellable) {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear credential state: ${e.message}")
            } finally {
                auth.signOut()
                onSignedOut()
            }
        }
    }

    private fun mapAuthError(e: Exception, isSignUp: Boolean): String {
        val code = (e as? FirebaseAuthException)?.errorCode.orEmpty()
        return when {
            e is FirebaseAuthWeakPasswordException ->
                "Password must be at least 6 characters."

            e is FirebaseAuthUserCollisionException ->
                "An account with this email already exists. Try signing in."

            e is FirebaseAuthInvalidUserException ->
                "No account found for this email. Switch to Sign Up to create one."

            e is FirebaseAuthInvalidCredentialsException ->
                "Invalid email or password. Please check and try again."

            code == "ERROR_OPERATION_NOT_ALLOWED" ||
                e.message.orEmpty().contains("CONFIGURATION_NOT_FOUND", ignoreCase = true) ||
                e.message.orEmpty().contains("operation-not-allowed", ignoreCase = true) ->
                "Email/Password Sign-In needs to be enabled in Firebase Console."

            e.message.orEmpty().contains("network", ignoreCase = true) ->
                "Network error. Please check your internet connection."

            else -> e.localizedMessage
                ?: if (isSignUp) "Could not create account. Please try again." else "Sign in failed. Please try again."
        }
    }
}
