package org.thoughtcrime.securesms.allin.media

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.thoughtcrime.securesms.websession.WebSignInActivity

/**
 * AllIn: "Sign in with Google" for Media. The family's movie, TV and music sites share one Google sign-in (an
 * oauth2-proxy at arr.jason.ky whose cookie covers all of jason.ky). Opening movies.jason.ky sends you through Google
 * and back; once the browser is on movies.jason.ky again, the sign-in cookie is set and [MediaApi.keysFromSignIn]
 * can read each site's key.
 */
class MediaSignInActivity : WebSignInActivity() {

  companion object {
    @JvmStatic
    fun createIntent(context: Context): Intent {
      return Intent(context, MediaSignInActivity::class.java)
    }
  }

  override val signInUrl: String get() = "${MediaSection.MOVIES.baseUrl}/initialize.json"

  override val successMessage = "Signed in with Google"

  override fun isSignedIn(uri: Uri): Boolean {
    return uri.host == MediaSection.MOVIES.host && MediaApi.signInCookie() != null
  }

  override fun onSignedIn() {
    setResult(Activity.RESULT_OK)
  }
}
