package org.thoughtcrime.securesms.allin.media

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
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
 * AllIn: settings for the Media entry, pinned above the chat list while enabled and signed in to at least one site.
 * "Signing in" to a site means giving its API key, which is checked with the site before it's saved.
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
  private var signingIn by mutableStateOf<MediaSection?>(null)
  private var checking by mutableStateOf(false)
  private var error by mutableStateOf<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    theme.onCreate(this)
    super.onCreate(savedInstanceState)

    setContent {
      SignalTheme {
        MediaSettingsScreen(
          enabled = enabled,
          signedIn = signedIn,
          onEnabledChanged = {
            SignalStore.media.enabled = it
            enabled = it
          },
          onSectionClick = { section ->
            if (section in signedIn) {
              section.apiKey = ""
              load()
            } else {
              error = null
              signingIn = section
            }
          },
          onOpenClick = { startActivity(MediaActivity.createIntent(this)) },
          onNavigationClick = { finish() }
        )

        signingIn?.let { section ->
          KeyDialog(
            section = section,
            checking = checking,
            error = error,
            onDismiss = {
              if (!checking) signingIn = null
            },
            onSubmit = { key -> signIn(section, key) }
          )
        }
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

  private fun signIn(section: MediaSection, key: String) {
    val trimmed = key.trim()
    if (!Regex("^[A-Za-z0-9]{16,64}$").matches(trimmed)) {
      error = "That doesn't look like an API key: it should be 32 letters and numbers."
      return
    }
    checking = true
    error = null
    lifecycleScope.launch {
      val problem = withContext(Dispatchers.IO) { MediaApi.checkKey(section, trimmed) }
      checking = false
      if (problem == null) {
        section.apiKey = trimmed
        signingIn = null
        load()
      } else {
        error = problem
      }
    }
  }
}

@Composable
private fun MediaSettingsScreen(
  enabled: Boolean,
  signedIn: Set<MediaSection>,
  onEnabledChanged: (Boolean) -> Unit,
  onSectionClick: (MediaSection) -> Unit,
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
        }

        MediaSection.entries.forEach { section ->
          item {
            if (section in signedIn) {
              Rows.TextRow(
                text = "${section.label}: signed in to ${section.host}",
                label = "Tap to sign out",
                onClick = { onSectionClick(section) }
              )
            } else {
              Rows.TextRow(
                text = "${section.label}: sign in to ${section.host}",
                label = "Use the site's API key (on the site: Settings › General › API Key)",
                onClick = { onSectionClick(section) }
              )
            }
          }
        }

        item {
          Rows.TextRow(
            text = "Books",
            label = "Coming soon",
            enabled = false
          )
        }
      }
    }
  }
}

@Composable
private fun KeyDialog(
  section: MediaSection,
  checking: Boolean,
  error: String?,
  onDismiss: () -> Unit,
  onSubmit: (String) -> Unit
) {
  var key by remember { mutableStateOf("") }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Sign in to ${section.host}") },
    text = {
      Column {
        Text(
          text = "Paste the API key from ${section.host} (Settings › General › API Key). It's kept encrypted on this phone.",
          style = MaterialTheme.typography.bodyMedium
        )
        OutlinedTextField(
          value = key,
          onValueChange = { key = it },
          singleLine = true,
          enabled = !checking,
          label = { Text("API key") },
          visualTransformation = PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
          modifier = Modifier.padding(top = 12.dp)
        )
        if (error != null) {
          Text(
            text = error,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp)
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = { onSubmit(key) }, enabled = !checking && key.isNotBlank()) {
        Text(if (checking) "Checking…" else "Sign in")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !checking) { Text("Cancel") }
    }
  )
}

@DayNightPreviews
@Composable
private fun MediaSettingsScreenPreview() {
  Previews.Preview {
    MediaSettingsScreen(
      enabled = true,
      signedIn = setOf(MediaSection.MOVIES),
      onEnabledChanged = {},
      onSectionClick = {},
      onOpenClick = {},
      onNavigationClick = {}
    )
  }
}
