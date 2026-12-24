package org.thoughtcrime.securesms.allin.media

import android.app.Activity
import android.content.Context
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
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
 * Books searches LibGen through Shelfmark ([BooksApi]; English EPUBs unless changed) and the person picks the file.
 * "Requests" (top right) lists what this person asked for, whether we got it yet, and downloads files to the phone.
 * Media only opens for the Google accounts the server allows ([MediaApi.verifyAccess]).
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
  private var booksSignedIn by mutableStateOf(false)
  private var denied by mutableStateOf<String?>(null)

  private var bookTerm by mutableStateOf("")
  private var bookFormat by mutableStateOf(BooksApi.DEFAULT_FORMAT)
  private var bookLanguage by mutableStateOf(BooksApi.DEFAULT_LANGUAGE)
  private var bookResults by mutableStateOf<List<BookRelease>?>(null)
  private var bookSearchedFor by mutableStateOf("")
  private var selectedBook by mutableStateOf<BookRelease?>(null)
  private var bookState by mutableStateOf<String?>(null)

  /** Asked for or tracked just now; the message comes once, so there is nothing to stop. */
  private var bookAsked by mutableStateOf(false)

  /** Whether this person tracks the open item; null while unknown. */
  private var tracked by mutableStateOf<Boolean?>(null)

  private var showRequests by mutableStateOf(false)
  private var loadingRequests by mutableStateOf(false)
  private var requests by mutableStateOf<List<RequestEntry>?>(null)
  private var openRequest by mutableStateOf<RequestEntry?>(null)
  private var requestFiles by mutableStateOf<List<RequestFile>?>(null)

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
      refreshSignIn()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    theme.onCreate(this)
    super.onCreate(savedInstanceState)

    setContent {
      SignalTheme {
        BackHandler(enabled = selected != null || selectedBook != null || showRequests) { back() }

        if (denied != null) {
          Scaffolds.Settings(title = "Media", onNavigationClick = { finish() }, navigationIcon = SignalIcons.ArrowStart.imageVector) { padding ->
            Box(modifier = Modifier.padding(padding)) { Note(denied!!) }
          }
          return@SignalTheme
        }

        if (showRequests) {
          RequestsScreen(
            requests = requests,
            open = openRequest,
            files = requestFiles,
            busy = loadingRequests,
            message = message,
            onRefresh = { loadRequests() },
            onOpen = { openRequest(it) },
            onDownload = { download(it) },
            onBack = { back() }
          )
          return@SignalTheme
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
          tracked = tracked,
          onTrack = { item, on -> track(item, on) },
          bookState = bookState,
          bookAsked = bookAsked,
          onBackToResults = {
            selected = null
            message = null
          },
          booksSignedIn = booksSignedIn,
          books = BooksState(bookTerm, bookFormat, bookLanguage, bookResults, bookSearchedFor, selectedBook),
          onBookTermChange = { bookTerm = it },
          onBookFormat = { bookFormat = it },
          onBookLanguage = { bookLanguage = it },
          onBookSearch = { searchBooks() },
          onBookClick = { openBook(it) },
          onBookRequest = { requestBook(it) },
          onRequestsClick = {
            showRequests = true
            openRequest = null
            message = null
            loadRequests()
          },
          onSignInClick = {
            message = null
            googleSignIn.launch(MediaSignInActivity.createIntent(this))
          },
          onNavigationClick = { if (selected != null || selectedBook != null) back() else finish() }
        )
      }
    }
  }

  override fun onResume() {
    super.onResume()
    theme.onResume(this)
    refreshSignIn()
    if (SignalStore.media.anySignedIn) {
      lifecycleScope.launch {
        val access = withContext(Dispatchers.IO) { MediaApi.verifyAccess() }
        if (access == MediaApi.Access.DENIED) denied = MediaApi.NOT_ALLOWED
        MediaApi.accessMessage(access)?.let { if (access != MediaApi.Access.DENIED) message = it }
        refreshSignIn()
      }
    }
  }

  private fun refreshSignIn() {
    val allowed = SignalStore.media.allowed
    signedIn = if (allowed) MediaSection.entries.filter { it.signedIn }.toSet() else emptySet()
    booksSignedIn = allowed && MediaApi.signInCookie() != null
  }

  private fun back() {
    message = null
    when {
      showRequests && openRequest != null -> {
        openRequest = null
        requestFiles = null
      }
      showRequests -> showRequests = false
      selectedBook != null -> selectedBook = null
      selected != null -> selected = null
      else -> finish()
    }
  }

  private fun searchBooks() {
    val term = bookTerm.trim()
    if (term.isEmpty() || busy) return
    busy = true
    message = null
    lifecycleScope.launch {
      try {
        bookResults = withContext(Dispatchers.IO) { BooksApi.search(term, bookFormat, bookLanguage) }
        bookSearchedFor = term
      } catch (e: MediaException) {
        Log.w(TAG, "Book search failed", e)
        message = e.message
      } finally {
        busy = false
      }
    }
  }

  private fun requestBook(release: BookRelease) {
    if (busy) return
    busy = true
    message = null
    lifecycleScope.launch {
      message = try {
        withContext(Dispatchers.IO) { BooksApi.request(release) }.also { if (selectedBook?.sourceId == release.sourceId) bookAsked = true }
      } catch (e: MediaException) {
        Log.w(TAG, "Book request failed", e)
        e.message
      } finally {
        busy = false
      }
    }
  }

  private fun loadRequests() {
    if (loadingRequests) return
    loadingRequests = true
    message = null
    lifecycleScope.launch {
      try {
        requests = withContext(Dispatchers.IO) { MediaApi.myRequests() }
      } catch (e: MediaException) {
        Log.w(TAG, "Couldn't load requests", e)
        message = e.message
      } finally {
        loadingRequests = false
      }
    }
  }

  private fun openRequest(entry: RequestEntry) {
    openRequest = entry
    requestFiles = null
    message = null
    lifecycleScope.launch {
      val files = try {
        withContext(Dispatchers.IO) { MediaApi.files(entry) }
      } catch (e: MediaException) {
        if (openRequest?.key == entry.key) message = e.message
        emptyList()
      }
      // Another one may have been opened meanwhile.
      if (openRequest?.key == entry.key) requestFiles = files
    }
  }

  /** Hands the file to Android's download manager (keeps going in the background, shows progress, lands in Downloads). */
  private fun download(file: RequestFile) {
    val cookie = BooksApi.cookieHeader()
    if (cookie == null) {
      message = "Sign in with Google again first."
      return
    }
    val name = file.name.substringAfterLast('/').replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "download" }
    try {
      val request = DownloadManager.Request(Uri.parse(file.url))
        .addRequestHeader("Cookie", cookie)
        .addRequestHeader("User-Agent", "OhanaMessenger/1.0")
        .setTitle(name)
        .setDescription("Ohana Messenger")
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
      (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
      Toast.makeText(this, "Downloading $name to Downloads", Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
      Log.w(TAG, "Couldn't start the download", e)
      message = "Couldn't start the download."
    }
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
    tracked = null
    message = null
    if (item.libraryId == null) return
    lifecycleScope.launch {
      try {
        replace(withContext(Dispatchers.IO) { MediaApi.details(item) })
      } catch (e: MediaException) {
        // The search result is good enough.
      }
      loadTracked(item.key)
    }
  }

  /** Looks up whether the open item is tracked (after opening it, and once it lands on the list). */
  private suspend fun loadTracked(key: String) {
    val item = selected?.takeIf { it.key == key && it.libraryId != null } ?: return
    val on = try {
      withContext(Dispatchers.IO) { MediaApi.isTracked(item) }
    } catch (e: MediaException) {
      Log.w(TAG, "Couldn't look up tracking", e)
      // Tracking something twice does no harm, so the button stays usable.
      if (selected?.key == key) {
        tracked = false
        message = "Couldn't check whether you already track this."
      }
      return
    }
    if (selected?.key == key) tracked = on
  }

  private fun track(item: MediaItem, on: Boolean) {
    if (busy) return
    busy = true
    message = null
    lifecycleScope.launch {
      try {
        val now = withContext(Dispatchers.IO) { MediaApi.track(item, on) }
        if (selected?.key == item.key) tracked = now
        message = if (now) "Tracking it. Jarvis sends you a Signal message when it's updated." else "You no longer track it."
      } catch (e: MediaException) {
        Log.w(TAG, "Tracking failed", e)
        message = e.message
      } finally {
        busy = false
      }
    }
  }

  private fun openBook(book: BookRelease) {
    selectedBook = book
    bookState = null
    bookAsked = false
    message = null
    lifecycleScope.launch {
      val state = try {
        withContext(Dispatchers.IO) { BooksApi.state(book.sourceId) }
      } catch (e: MediaException) {
        null
      }
      if (selectedBook?.sourceId == book.sourceId) bookState = state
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
        val result = withContext(Dispatchers.IO) { action() }
        replace(result)
        message = done
        if (tracked == null) loadTracked(result.key)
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
  tracked: Boolean?,
  onTrack: (MediaItem, Boolean) -> Unit,
  bookState: String?,
  bookAsked: Boolean,
  onBackToResults: () -> Unit,
  booksSignedIn: Boolean,
  books: BooksState,
  onBookTermChange: (String) -> Unit,
  onBookFormat: (String) -> Unit,
  onBookLanguage: (String) -> Unit,
  onBookSearch: () -> Unit,
  onBookClick: (BookRelease) -> Unit,
  onBookRequest: (BookRelease) -> Unit,
  onRequestsClick: () -> Unit,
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
      if (signedIn.isNotEmpty() || booksSignedIn) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
          horizontalArrangement = Arrangement.End
        ) {
          OutlinedButton(onClick = onRequestsClick) { Text("Requests") }
        }
      }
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
        section == null && !booksSignedIn -> SignInPrompt(BooksApi.HOST, busy, message, onSignInClick)
        section == null && books.selected != null -> BookDetail(books.selected, bookState, bookAsked, busy, message, onBookRequest, onBackToResults = onNavigationClick)
        section == null -> {
          BookSearchBar(books, busy, onBookTermChange, onBookFormat, onBookLanguage, onBookSearch)
          if (message != null) StatusText(message, Modifier.padding(horizontal = 16.dp))
          BookResults(books.results, books.searchedFor, onBookClick)
        }
        section !in signedIn -> SignInPrompt(section.host, busy, message, onSignInClick)
        selected != null -> Detail(selected, tracked, busy, message, onAdd, onSearchNow, onTrack, onBackToResults)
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
  tracked: Boolean?,
  busy: Boolean,
  message: String?,
  onAdd: (MediaItem, Boolean) -> Unit,
  onSearchNow: (MediaItem) -> Unit,
  onTrack: (MediaItem, Boolean) -> Unit,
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
      if (item.libraryId != null && item.state != MediaState.NONE) {
        OutlinedButton(onClick = { onTrack(item, tracked != true) }, enabled = !busy && tracked != null) {
          Text(if (tracked == true) "✓ Tracking (stop)" else "Track")
        }
      }
      if (busy) CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
    }

    if (message != null) StatusText(message, Modifier.padding(top = 8.dp))
    if (item.libraryId != null && item.state != MediaState.NONE) {
      StatusText(
        when (item.type) {
          MediaType.MOVIE -> "Track: a Signal message when it arrives or a better copy replaces it."
          MediaType.SERIES -> "Track: a Signal message each time new episodes arrive."
          MediaType.ARTIST, MediaType.ALBUM -> "Track: a Signal message each time new music by this artist arrives."
        },
        Modifier.padding(top = 8.dp)
      )
    }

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

/** Posters, shrunk to below 800px wide and kept in memory (up to 24 MB) for this run of the app. */
private object Posters {
  private val cache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
    // RGB_565: two bytes for each dot.
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 2
  }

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

/** What the Books tab shows. */
private data class BooksState(
  val term: String,
  val format: String,
  val language: String,
  val results: List<BookRelease>?,
  val searchedFor: String,
  val selected: BookRelease?
)

@Composable
private fun SignInPrompt(host: String, busy: Boolean, message: String?, onSignInClick: () -> Unit) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(24.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Text(
      text = "Sign in with the Google account you use for $host.",
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center
    )
    Button(onClick = onSignInClick, enabled = !busy, modifier = Modifier.padding(top = 12.dp)) { Text("Sign in with Google") }
    if (message != null) StatusText(message, Modifier.padding(top = 8.dp))
  }
}

@Composable
private fun BookSearchBar(
  books: BooksState,
  busy: Boolean,
  onTermChange: (String) -> Unit,
  onFormat: (String) -> Unit,
  onLanguage: (String) -> Unit,
  onSearch: () -> Unit
) {
  val focus = LocalFocusManager.current
  val submit = {
    focus.clearFocus()
    onSearch()
  }
  Column {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      OutlinedTextField(
        value = books.term,
        onValueChange = onTermChange,
        singleLine = true,
        placeholder = { Text("Search for a book or author") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.weight(1f)
      )
      Spacer(modifier = Modifier.width(8.dp))
      if (busy) {
        CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
      } else {
        Button(onClick = submit, enabled = books.term.isNotBlank()) { Text("Search") }
      }
    }
    Row(
      modifier = Modifier
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 16.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      BooksApi.FORMATS.forEach { f ->
        FilterChip(selected = books.format == f, onClick = { onFormat(f) }, label = { Text(f.uppercase()) })
      }
    }
    Row(
      modifier = Modifier
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 16.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      BooksApi.LANGUAGES.forEach { (code, label) ->
        FilterChip(selected = books.language == code, onClick = { onLanguage(code) }, label = { Text(label) })
      }
    }
    Text(
      text = "Searching LibGen through ${BooksApi.HOST}",
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )
  }
}

private fun bookLine(book: BookRelease): String =
  listOf(book.format.uppercase(), book.size, book.language.uppercase()).filter { it.isNotBlank() }.joinToString(" · ")

@Composable
private fun BookResults(results: List<BookRelease>?, searchedFor: String, onClick: (BookRelease) -> Unit) {
  if (results == null) return
  if (results.isEmpty()) {
    Note("Nothing found for “$searchedFor”. Try another format or language.")
    return
  }
  LazyColumn(modifier = Modifier.fillMaxSize()) {
    items(results, key = { it.sourceId }) { book ->
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .clickable { onClick(book) }
          .padding(horizontal = 16.dp, vertical = 10.dp)
      ) {
        Text(book.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (book.author.isNotBlank()) {
          Text(book.author, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(bookLine(book), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Dividers.Default()
    }
  }
}

@Composable
private fun BookDetail(book: BookRelease, state: String?, asked: Boolean, busy: Boolean, message: String?, onRequest: (BookRelease) -> Unit, onBackToResults: () -> Unit) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 16.dp)
  ) {
    TextButton(onClick = onBackToResults) { Text("‹ Back to results") }
    Text(book.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 4.dp))
    Text(bookLine(book), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    val have = state == "complete"
    val onItsWay = state != null && !have && state != "error" && state != "cancelled"
    if (have || onItsWay) {
      Text(
        text = if (have) "✓ We have it" else "Already asked for, on its way",
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.SemiBold,
        color = if (have) Color(0xFF34A853) else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = 12.dp)
      )
    }
    Row(modifier = Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = { onRequest(book) }, enabled = !busy && !asked) {
        Text(if (asked) "✓ Done" else if (have) "Add to my requests" else if (onItsWay) "Track" else "Get this one")
      }
      if (busy) CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
    }
    if (message != null) StatusText(message, Modifier.padding(top = 8.dp))
    Text(
      text = "It goes into the family book library, and shows up under My requests, where you can download it to this phone. Jarvis sends you a Signal message when it's there.",
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(top = 16.dp, bottom = 32.dp)
    )
  }
}

@Composable
private fun RequestBadge(state: RequestState) {
  val (text, color) = when (state) {
    RequestState.GOT -> "Got it" to Color(0xFF34A853)
    RequestState.SOME -> "Some of it" to Color(0xFFF9A825)
    RequestState.GETTING -> "Still getting" to Color(0xFFF9A825)
    RequestState.FAILED -> "Problem" to Color(0xFFD93025)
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

private fun kindLabel(entry: RequestEntry): String = when (entry.section) {
  MediaSection.MOVIES -> "Movie"
  MediaSection.TV -> "TV show"
  MediaSection.MUSIC -> "Music"
  null -> "Book"
}

@Composable
private fun RequestsScreen(
  requests: List<RequestEntry>?,
  open: RequestEntry?,
  files: List<RequestFile>?,
  busy: Boolean,
  message: String?,
  onRefresh: () -> Unit,
  onOpen: (RequestEntry) -> Unit,
  onDownload: (RequestFile) -> Unit,
  onBack: () -> Unit
) {
  Scaffolds.Settings(
    title = if (open == null) "My requests" else open.title,
    onNavigationClick = onBack,
    navigationIcon = SignalIcons.ArrowStart.imageVector
  ) { paddingValues ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(paddingValues)
    ) {
      if (open == null) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "Movies, shows and music you asked for or track in Ohana Messenger, and books asked for on this phone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
          )
          if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
          } else {
            TextButton(onClick = onRefresh) { Text("Refresh") }
          }
        }
        if (message != null) StatusText(message, Modifier.padding(horizontal = 16.dp))
        when {
          requests == null -> Unit
          requests.isEmpty() -> Note("Nothing requested or tracked yet. Search in Movies, TV Shows, Music or Books and ask for something.")
          else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(requests, key = { it.key }) { entry ->
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .clickable { onOpen(entry) }
                  .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                  Text(
                    text = entry.title + (entry.year?.let { " ($it)" } ?: ""),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                  )
                  Text(
                    text = kindLabel(entry) + " · " + entry.statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                  )
                }
                RequestBadge(entry.state)
              }
              Dividers.Default()
            }
          }
        }
      } else {
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(kindLabel(open) + " · " + open.statusText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            RequestBadge(open.state)
          }
          if (message != null) StatusText(message, Modifier.padding(top = 8.dp))
        }
        when {
          files == null -> Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
          }
          files.isEmpty() -> Note(if (open.state == RequestState.GOT) "No files to download." else "Nothing to download yet. Check back once it's in.")
          else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(files, key = { it.url }) { file ->
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
              ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                  Text(file.name.substringAfterLast('/'), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                  if (file.size.isNotBlank()) {
                    Text(file.size, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                  }
                }
                OutlinedButton(onClick = { onDownload(file) }) { Text("Download") }
              }
              Dividers.Default()
            }
          }
        }
      }
    }
  }
}
