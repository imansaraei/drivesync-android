package com.example.data.drive

import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await

/** Drive needs the user to (re)grant access in the app UI. */
class DriveConsentRequiredException : Exception("Google Drive access needs to be granted in the app")

/**
 * Drive authorization via Google Play services. After the first in-app consent, [accessToken] returns
 * fresh tokens silently, including from background workers, so there is no refresh token to manage.
 *
 * Requires an OAuth client of type "Android" in Google Cloud for this package name + signing SHA-1.
 */
object DriveAuth {
    /** Per-file access: the app only sees files it created. Non-sensitive, so no Google verification needed. */
    private val SCOPE = Scope("https://www.googleapis.com/auth/drive.file")

    private fun request() = AuthorizationRequest.builder().setRequestedScopes(listOf(SCOPE)).build()

    /** May return a result with [AuthorizationResult.hasResolution] = true, meaning UI is needed. */
    suspend fun authorize(context: Context): AuthorizationResult =
        Identity.getAuthorizationClient(context).authorize(request()).await()

    fun resultFromIntent(context: Context, data: Intent?): AuthorizationResult =
        Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)

    suspend fun accessToken(context: Context): String {
        val result = authorize(context)
        if (result.hasResolution()) throw DriveConsentRequiredException()
        return result.accessToken ?: throw DriveConsentRequiredException()
    }
}
