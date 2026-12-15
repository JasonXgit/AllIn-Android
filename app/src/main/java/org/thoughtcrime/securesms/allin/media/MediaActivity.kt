package org.thoughtcrime.securesms.allin.media

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.signal.core.ui.compose.Dividers
import org.signal.core.ui.compose.Scaffolds
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.BaseActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.util.DynamicNoActionBarTheme
import java.io.IOException

/**
 * AllIn: the Media screen, opened from the row pinned above the chat list. Movies, TV Shows and Music search
 * Jason's servers ([MediaApi]); tapping a result shows its synopsis and either that we have it, or buttons to put it
 * on the request list (with the server's default settings) or to add it and start looking for it right away.
 * Books isn't connected yet.
 */
class MediaActivity : BaseActivity() {

  companion object {
    private val TAG = Log.tag(MediaActivity::class.java)

    @JvmStatic
    fun createIntent(context: Context): Intent {
      return Intent(context, MediaActivity::class.java)
    }
  }

  private val theme = DynamicNoActionBarTheme()

  /** null = Books. */
  private var section by mutableStateOf<MediaSection?>(MediaSection.MOVIES)
  private val terms = mutableStateMapOf<MediaSection, String>()
  private val results = mutableStateMapOf<MediaSection, List<MediaItem>>()
  private val searchedFor = mutableStateMapOf<MediaSection, String>()
  private var selected by mutableStateOf<MediaItem?>(null)
  private var busy by mutableStateOf(false)
  private var message by mutableStateOf<String?>(null)
  private var signedIn by mutableStateOf(emptySet<MediaSection>())

  private val googleSignIn = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
    busy = true
    message = "Signing in…"
    lifecycleScope.launch {
      message = withContext(Dispatchers.IO) {
        if (!SignalStore.media.enabled) SignalStore.media.enabled = true
        MediaApi.keysFromSignIn()
      }
      busy = false
      signedIn = MediaSection.entries.filter { it.signedIn }.toSet()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    theme.onCreate(this)
    super.onCreate(savedInstanceState)

    setContent {
      SignalTheme {
        BackHandler(enabled = selected != null) {
          selected = null
          message = null
        }

        MediaScreen(
          section = section,
          signedIn = signedIn,
          term = section?.let { terms[it] } ?: "",
          results = section?.let { results[it] },
          searchedFor = section?.let { searchedFor[it] } ?: "",
          selected = selected,
          busy = busy,
          message = message,
          onSectionClick = {
            section = it
            selected = null
            message = null
          },
          onTermChange = { term -> section?.let { terms[it] = term } },
          onSearch = { search() },
          onItemClick = { open(it) },
          onAdd = { item, now -> run(if (now) "Added to the request list. Searching for it now." else "Added to the request list.") { MediaApi.add(item, now) } },
          onSearchNow = { item -> run("Searching for it now. It can take a while to download.") { MediaApi.searchNow(item) } },
          onBackToResults = {
            selected = null
            message = null
          },
          onSignInClick = {
            message = null
            googleSignIn.launch(MediaSignInActivity.createIntent(this))
          },
          onNavigationClick = { if (selected != null) selected = null else finish() }
        )
      }
    }
  }

  override fun onResume() {
    super.onResume()
    theme.onResume(this)
    signedIn = MediaSection.entries.filter { it.signedIn }.toSet()
  }

  private fun search() {
    val current = section ?: return
    val term = terms[current]?.trim().orEmpty()
    if (term.isEmpty() || busy) return
    busy = true
    message = null
    lifecycleScope.launch {
      try {
        results[current] = withContext(Dispatchers.IO) { MediaApi.search(current, term) }
        searchedFor[current] = term
      } catch (e: MediaException) {
        Log.w(TAG, "Search failed", e)
        message = e.message
      } finally {
        busy = false
      }
    }
  }

  private fun open(item: MediaItem) {
    selected = item
    message = null
    if (item.libraryId == null) return
    lifecycleScope.launch {
      try {
        replace(withContext(Dispatchers.IO) { MediaApi.details(item) })
      } catch (e: MediaException) {
        // The search result is good enough.
      }
    }
  }

  /** Replaces [item] in the open detail and in the results it came from. */
  private fun replace(item: MediaItem) {
    if (selected?.key == item.key) selected = item
    results[item.section] = results[item.section].orEmpty().map { if (it.key == item.key) item else it }
  }

  private fun run(done: String, action: () -> MediaItem) {
    if (busy) return
    busy = true
    message = null
    lifecycleScope.launch {
      try {
        replace(withContext(Dispatchers.IO) { action() })
        message = done
      } catch (e: MediaException) {
        Log.w(TAG, "Media action failed", e)
        message = e.message
      } finally {
        busy = false
      }
    }
  }
}

@Composable
private fun MediaScreen(
  section: MediaSection?,
  signedIn: Set<MediaSection>,
  term: String,
  results: List<MediaItem>?,
  searchedFor: String,
  selected: MediaItem?,
  busy: Boolean,
  message: String?,
  onSectionClick: (MediaSection?) -> Unit,
  onTermChange: (String) -> Unit,
  onSearch: () -> Unit,
  onItemClick: (MediaItem) -> Unit,
  onAdd: (MediaItem, Boolean) -> Unit,
  onSearchNow: (MediaItem) -> Unit,
  onBackToResults: () -> Unit,
  onSignInClick: () -> Unit,
  onNavigationClick: () -> Unit
) {
  Scaffolds.Settings(
    title = "Media",
    onNavigationClick = onNavigationClick,
    navigationIcon = SignalIcons.ArrowStart.imageVector
  ) { paddingValues ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(paddingValues)
    ) {
      Row(
        modifier = Modifier
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        MediaSection.entries.forEach { s ->
          FilterChip(selected = section == s, onClick = { onSectionClick(s) }, label = { Text(s.label) })
        }
        FilterChip(selected = section == null, onClick = { onSectionClick(null) }, label = { Text("Books") })
      }

      when {
        section == null -> Note("Books are coming soon.")
        section !in signedIn -> {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
          ) {
            Text(
              text = "Sign in with the Google account you use for ${section.host}.",
              style = MaterialTheme.typography.bodyLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
            Button(onClick = onSignInClick, enabled = !busy, modifier = Modifier.padding(top = 12.dp)) { Text("Sign in with Google") }
            if (message != null) StatusText(message, Modifier.padding(top = 8.dp))
          }
        }
        selected != null -> Detail(selected, busy, message, onAdd, onSearchNow, onBackToResults)
        else -> {
          SearchBar(section, term, busy, onTermChange, onSearch)
          if (message != null) StatusText(message, Modifier.padding(horizontal = 16.dp))
          Results(results, searchedFor, onItemClick)
        }
      }
    }
  }
}

@Composable
private fun SearchBar(section: MediaSection, term: String, busy: Boolean, onTermChange: (String) -> Unit, onSearch: () -> Unit) {
  val focus = LocalFocusManager.current
  val submit = {
    focus.clearFocus()
    onSearch()
  }
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    OutlinedTextField(
      value = term,
      onValueChange = onTermChange,
      singleLine = true,
      placeholder = { Text(section.searchHint) },
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
      keyboardActions = KeyboardActions(onSearch = { submit() }),
      shape = RoundedCornerShape(24.dp),
      modifier = Modifier.weight(1f)
    )
    Spacer(modifier = Modifier.width(8.dp))
    if (busy) {
      CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
    } else {
      Button(onClick = submit, enabled = term.isNotBlank()) { Text("Search") }
    }
  }
}

@Composable
private fun Results(results: List<MediaItem>?, searchedFor: String, onItemClick: (MediaItem) -> Unit) {
  if (results == null) return
  if (results.isEmpty()) {
    Note("Nothing found for “$searchedFor”.")
    return
  }
  LazyColumn(modifier = Modifier.fillMaxSize()) {
    items(results, key = { it.key }) { item ->
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .clickable { onItemClick(item) }
          .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Poster(item, width = 56.dp, height = if (item.section == MediaSection.MUSIC) 56.dp else 84.dp)
        Column(
          modifier = Modifier
            .weight(1f)
            .padding(horizontal = 14.dp)
        ) {
          Text(
            text = item.title + (item.year?.let { " ($it)" } ?: ""),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
          if (item.subtitle.isNotBlank()) {
            Text(
              text = item.subtitle,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        }
        Badge(item.state)
      }
      Dividers.Default()
    }
  }
}

@Composable
private fun Badge(state: MediaState) {
  val (text, color) = when (state) {
    MediaState.HAVE -> "We have it" to Color(0xFF34A853)
    MediaState.PARTIAL -> "Some of it" to Color(0xFFF9A825)
    MediaState.WANTED -> "Requested" to Color(0xFFF9A825)
    MediaState.NONE -> return
  }
  Text(
    text = text,
    style = MaterialTheme.typography.labelMedium,
    fontWeight = FontWeight.SemiBold,
    color = color,
    modifier = Modifier
      .background(color.copy(alpha = 0.18f), RoundedCornerShape(8.dp))
      .padding(horizontal = 8.dp, vertical = 2.dp)
  )
}

@Composable
private fun Detail(
  item: MediaItem,
  busy: Boolean,
  message: String?,
  onAdd: (MediaItem, Boolean) -> Unit,
  onSearchNow: (MediaItem) -> Unit,
  onBackToResults: () -> Unit
) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 16.dp)
  ) {
    TextButton(onClick = onBackToResults) { Text("‹ Back to results") }

    Row(verticalAlignment = Alignment.Top) {
      Poster(item, width = 130.dp, height = if (item.section == MediaSection.MUSIC) 130.dp else 195.dp)
      Column(
        modifier = Modifier
          .weight(1f)
          .padding(start = 16.dp)
      ) {
        Text(
          text = item.title + (item.year?.let { " ($it)" } ?: ""),
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.SemiBold
        )
        if (item.subtitle.isNotBlank()) {
          Text(
            text = item.subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp)
          )
        }
        Text(
          text = (if (item.state == MediaState.HAVE) "✓ " else "") + item.stateText,
          style = MaterialTheme.typography.bodyLarge,
          fontWeight = FontWeight.SemiBold,
          color = if (item.state == MediaState.HAVE) Color(0xFF34A853) else MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.padding(top = 12.dp)
        )
      }
    }

    Row(
      modifier = Modifier.padding(top = 16.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      when (item.state) {
        MediaState.NONE -> {
          OutlinedButton(onClick = { onAdd(item, false) }, enabled = !busy) { Text("Add to request list") }
          Button(onClick = { onAdd(item, true) }, enabled = !busy) { Text("Search now") }
        }
        MediaState.WANTED, MediaState.PARTIAL -> {
          Button(onClick = { onSearchNow(item) }, enabled = !busy) { Text("Search now") }
        }
        MediaState.HAVE -> Unit
      }
      if (busy) CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
    }

    if (message != null) StatusText(message, Modifier.padding(top = 8.dp))

    Text(
      text = item.overview.ifBlank { "No synopsis available." },
      style = MaterialTheme.typography.bodyLarge,
      modifier = Modifier.padding(top = 16.dp, bottom = 32.dp)
    )
  }
}

@Composable
private fun StatusText(text: String, modifier: Modifier = Modifier) {
  Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier
  )
}

@Composable
private fun Note(text: String) {
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .padding(24.dp),
    contentAlignment = Alignment.Center
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center
    )
  }
}

@Composable
private fun Poster(item: MediaItem, width: Dp, height: Dp) {
  val bitmap by produceState<ImageBitmap?>(initialValue = Posters.cached(item.posterUrl), item.posterUrl) {
    if (value == null) value = withContext(Dispatchers.IO) { Posters.load(item.posterUrl) }
  }
  Box(
    modifier = Modifier
      .size(width = width, height = height)
      .clip(RoundedCornerShape(6.dp))
      .background(MaterialTheme.colorScheme.surfaceVariant),
    contentAlignment = Alignment.Center
  ) {
    val image = bitmap
    if (image != null) {
      Image(bitmap = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    } else {
      Icon(
        painter = painterResource(R.drawable.symbol_video_24),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(24.dp)
      )
    }
  }
}

/** Posters, shrunk to at most ~400px and kept in memory for this run of the app. */
private object Posters {
  private val cache = LruCache<String, ImageBitmap>(80)

  fun cached(url: String?): ImageBitmap? = url?.let { cache.get(it) }

  fun load(url: String?): ImageBitmap? {
    if (url == null || !url.startsWith("https://")) return null
    cache.get(url)?.let { return it }
    return try {
      MediaApi.imageClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
        if (!response.isSuccessful) return null
        val bytes = response.body.bytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 400) sample *= 2
        val options = BitmapFactory.Options().apply {
          inSampleSize = sample
          inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()?.also { cache.put(url, it) }
      }
    } catch (e: IOException) {
      null
    }
  }
}
