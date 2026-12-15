package org.thoughtcrime.securesms.allin.media

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dividers
import org.signal.core.ui.compose.Previews
import org.signal.core.ui.compose.Rows
import org.signal.core.ui.compose.Scaffolds
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.BaseActivity
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.util.DynamicNoActionBarTheme

/**
 * AllIn: settings for the Media entry, pinned above the chat list while enabled and signed in. Signing in is one
 * "Sign in with Google" ([MediaSignInActivity]); the app then fetches each site's key itself.
 */
class MediaSettingsActivity : BaseActivity() {

  companion object {
    @JvmStatic
    fun createIntent(context: Context): Intent {
      return Intent(context, MediaSettingsActivity::class.java)
    }
  }

  private val theme = DynamicNoActionBarTheme()

  private var enabled by mutableStateOf(false)
  private var signedIn by mutableStateOf(emptySet<MediaSection>())
  private var working by mutableStateOf(false)
  private var message by mutableStateOf<String?>(null)

  private val googleSignIn = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    if (result.resultCode == Activity.RESULT_OK) fetchKeys()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    theme.onCreate(this)
    super.onCreate(savedInstanceState)

    setContent {
      SignalTheme {
        MediaSettingsScreen(
          enabled = enabled,
          signedIn = signedIn,
          working = working,
          message = message,
          onEnabledChanged = {
            SignalStore.media.enabled = it
            enabled = it
          },
          onSignInClick = {
            message = null
            googleSignIn.launch(MediaSignInActivity.createIntent(this))
          },
          onSignOutClick = {
            MediaApi.signOut()
            message = null
            load()
          },
          onOpenClick = { startActivity(MediaActivity.createIntent(this)) },
          onNavigationClick = { finish() }
        )
      }
    }
  }

  override fun onResume() {
    super.onResume()
    theme.onResume(this)
    load()
  }

  private fun load() {
    enabled = SignalStore.media.enabled
    signedIn = MediaSection.entries.filter { it.signedIn }.toSet()
  }

  private fun fetchKeys() {
    working = true
    message = "Signing in…"
    lifecycleScope.launch {
      message = withContext(Dispatchers.IO) { MediaApi.keysFromSignIn() }
      working = false
      load()
    }
  }
}

@Composable
private fun MediaSettingsScreen(
  enabled: Boolean,
  signedIn: Set<MediaSection>,
  working: Boolean,
  message: String?,
  onEnabledChanged: (Boolean) -> Unit,
  onSignInClick: () -> Unit,
  onSignOutClick: () -> Unit,
  onOpenClick: () -> Unit,
  onNavigationClick: () -> Unit
) {
  Scaffolds.Settings(
    title = "Media",
    onNavigationClick = onNavigationClick,
    navigationIcon = SignalIcons.ArrowStart.imageVector
  ) { paddingValues ->
    LazyColumn(modifier = Modifier.padding(paddingValues)) {
      item {
        Rows.ToggleRow(
          checked = enabled,
          text = "Show Media",
          label = "Pins Media to the top of your chat list: search for movies, TV shows and music on the family's " +
            "servers, see if we have them, and add them to the request list.",
          onCheckChanged = onEnabledChanged
        )
      }

      if (enabled) {
        item {
          Dividers.Default()
        }

        if (signedIn.isNotEmpty()) {
          item {
            Rows.TextRow(
              text = "Open Media",
              onClick = onOpenClick
            )
          }
          item {
            Rows.TextRow(
              text = "Signed in to " + signedIn.joinToString(", ") { it.label },
              label = "Tap to sign out",
              onClick = onSignOutClick,
              enabled = !working
            )
          }
        }

        if (signedIn.size < MediaSection.entries.size) {
          item {
            Rows.TextRow(
              text = "Sign in with Google",
              label = message ?: "Use the Google account you use for the family's movie, TV and music sites",
              onClick = onSignInClick,
              enabled = !working
            )
          }
        } else if (message != null) {
          item {
            Rows.TextRow(text = message, enabled = false)
          }
        }
      }
    }
  }
}

@DayNightPreviews
@Composable
private fun MediaSettingsScreenPreview() {
  Previews.Preview {
    MediaSettingsScreen(
      enabled = true,
      signedIn = emptySet(),
      working = false,
      message = null,
      onEnabledChanged = {},
      onSignInClick = {},
      onSignOutClick = {},
      onOpenClick = {},
      onNavigationClick = {}
    )
  }
}
