package org.thoughtcrime.securesms.allin.media

import androidx.annotation.WorkerThread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.websession.WebProfiles
import org.thoughtcrime.securesms.websession.WebSignInActivity
import java.io.IOException
import java.net.URLEncoder
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The Media screen's sections; Books is shown but not connected yet. */
enum class MediaSection(val label: String, val baseUrl: String, val apiPrefix: String, val preferredRoot: String, val searchHint: String) {
  MOVIES("Movies", "https://movies.jason.ky", "/api/v3", "/mnt/Main/Movies", "Search for a movie"),
  TV("TV Shows", "https://tv.jason.ky", "/api/v3", "/mnt/VolumeExp/Shows", "Search for a TV show"),
  MUSIC("Music", "https://music.jason.ky", "/api/v1", "/mnt/Main/Music", "Search for an artist or album");

  val host: String get() = baseUrl.removePrefix("https://")

  var apiKey: String
    get() = when (this) {
      MOVIES -> SignalStore.media.moviesKey
      TV -> SignalStore.media.tvKey
      MUSIC -> SignalStore.media.musicKey
    }
    set(value) {
      when (this) {
        MOVIES -> SignalStore.media.moviesKey = value
        TV -> SignalStore.media.tvKey = value
        MUSIC -> SignalStore.media.musicKey = value
      }
    }

  val signedIn: Boolean get() = apiKey.isNotEmpty()
}

/**
 * HAVE = downloaded; PARTIAL = some of it (episodes, tracks); WANTED = on the request list but nothing yet;
 * NONE = not on the request list.
 */
enum class MediaState { HAVE, PARTIAL, WANTED, NONE }

enum class MediaType { MOVIE, SERIES, ARTIST, ALBUM }

data class MediaItem(
  val section: MediaSection,
  val type: MediaType,
  /** Unique within a search, e.g. "movie:603". */
  val key: String,
  val title: String,
  val year: Int?,
  /** Short line under the title, e.g. "Album · Radiohead" or "HBO · 5 seasons". */
  val subtitle: String,
  val overview: String,
  val posterUrl: String?,
  /** Set when it's on the server (have, partial or wanted). */
  val libraryId: Int?,
  val state: MediaState,
  /** e.g. "We have 40 of 62 episodes". */
  val stateText: String,
  /** The server's own record of it, sent back when adding. */
  val raw: JSONObject
)

class MediaException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * AllIn: the Media screen's server side. Searches Jason's Radarr (movies.jason.ky), Sonarr (tv.jason.ky) and
 * Lidarr (music.jason.ky), says whether something is already there, and adds it to the request list with the same
 * settings the server's own request site (Seerr) uses. Same logic as the Windows app's app/allin/MediaApi.main.ts.
 *
 * The sites ask browsers for a Google sign-in, but their /api paths only need the app's own API key (X-Api-Key).
 * Cloudflare refuses some user agents, so requests name the app.
 */
object MediaApi {

  private val TAG = Log.tag(MediaApi::class.java)

  private const val USER_AGENT = "OhanaMessenger/1.0"
  private const val MAX_RESULTS = 30
  private const val PREFERRED_QUALITY = "Any"
  private const val PREFERRED_METADATA = "Standard"

  private val JSON = "application/json".toMediaType()

  private val client: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(40, TimeUnit.SECONDS)
      .followRedirects(false)
      .build()
  }

  /** Plain client for posters (they're on TMDB, TheTVDB and Lidarr's image cache). */
  val imageClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS)
      .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build()) }
      .build()
  }

  private fun call(section: MediaSection, apiKey: String, method: String, path: String, body: Any? = null): Any? {
    val requestBody: RequestBody? = body?.toString()?.toRequestBody(JSON)
    val request = Request.Builder()
      .url("${section.baseUrl}${section.apiPrefix}$path")
      .header("X-Api-Key", apiKey)
      .header("Accept", "application/json")
      .header("User-Agent", USER_AGENT)
      .method(method, requestBody)
      .build()

    try {
      client.newCall(request).execute().use { response ->
        val text = response.body.string()
        if (response.code == 401 || response.code == 403) {
          throw MediaException("${section.host} refused the key. Sign in again in Settings › Media.")
        }
        if (response.isRedirect) {
          throw MediaException("${section.host} sent a sign-in page instead of an answer.")
        }
        val json: Any? = try {
          if (text.isBlank()) null else JSONTokener(text).nextValue()
        } catch (e: JSONException) {
          null
        }
        if (!response.isSuccessful) {
          // The servers explain refused adds as [{ errorMessage }].
          val firstMessage = (json as? JSONArray)?.optJSONObject(0)?.optString("errorMessage")?.ifBlank { null }
          Log.w(TAG, "${request.url.encodedPath} answered ${response.code}")
          throw MediaException(firstMessage ?: "${section.host} answered with an error (${response.code}).")
        }
        return json
      }
    } catch (e: IOException) {
      throw MediaException("Can't reach ${section.host}. Check the internet connection.", e)
    }
  }

  private fun get(section: MediaSection, path: String): Any? = call(section, section.apiKey, "GET", path)

  private fun Any?.objects(): List<JSONObject> {
    val array = this as? JSONArray ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
  }

  private fun JSONObject.str(name: String): String = if (isNull(name)) "" else optString(name)

  private fun JSONObject.int(name: String): Int? = if (has(name) && !isNull(name)) optInt(name) else null

  /** The family sites' shared Google sign-in cookie (oauth2-proxy at arr.jason.ky, set for all of jason.ky). */
  private const val SIGN_IN_COOKIE = "_library_auth"

  /** The Google sign-in cookie from [MediaSignInActivity], if signed in. */
  fun signInCookie(): String? = WebSignInActivity.cookie(MediaSection.MOVIES.baseUrl, SIGN_IN_COOKIE)

  /**
   * After "Sign in with Google": reads each site's key the way its own web page does (the signed-in page settings,
   * initialize.json, include it), checks it and saves it. Returns an error message, or null when every site worked.
   */
  @WorkerThread
  fun keysFromSignIn(): String? {
    val cookie = signInCookie() ?: return "Sign-in didn't finish. Try again."
    val failed = mutableListOf<String>()
    for (section in MediaSection.entries) {
      val key = readKey(section, cookie)
      val problem = if (key == null) "no key" else checkKey(section, key)
      if (key != null && problem == null) {
        section.apiKey = key
      } else {
        Log.w(TAG, "Couldn't sign in to ${section.host}: $problem")
        failed += section.host
      }
    }
    return when {
      failed.size == MediaSection.entries.size -> "Couldn't sign in. That Google account may not have access to the family media sites."
      failed.isNotEmpty() -> "Signed in, except ${failed.joinToString(" and ")}."
      else -> null
    }
  }

  private fun readKey(section: MediaSection, cookie: String): String? {
    val request = Request.Builder()
      .url("${section.baseUrl}/initialize.json")
      .header("Cookie", "$SIGN_IN_COOKIE=$cookie")
      .header("Accept", "application/json")
      .header("User-Agent", USER_AGENT)
      .build()
    return try {
      client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) return null
        Regex("\"apiKey\"\\s*:\\s*\"([A-Za-z0-9]{16,64})\"").find(response.body.string())?.groupValues?.get(1)
      }
    } catch (e: IOException) {
      Log.w(TAG, "Couldn't reach ${section.host}", e)
      null
    }
  }

  /** Forgets every key and the Google sign-in cookie. */
  fun signOut() {
    MediaSection.entries.forEach { it.apiKey = "" }
    val cookies = WebProfiles.cookieManager(null)
    cookies.setCookie(MediaSection.MOVIES.baseUrl, "$SIGN_IN_COOKIE=; Max-Age=0; Domain=.jason.ky; Path=/")
    cookies.flush()
  }

  /** Checks a key; returns an error message, or null when it works. */
  @WorkerThread
  fun checkKey(section: MediaSection, apiKey: String): String? {
    return try {
      call(section, apiKey, "GET", "/system/status")
      null
    } catch (e: MediaException) {
      e.message
    }
  }

  private fun poster(raw: JSONObject, kind: String): String? {
    val images = raw.optJSONArray("images").objects()
    val url = raw.str("remotePoster").ifBlank { null }
      ?: raw.str("remoteCover").ifBlank { null }
      ?: images.firstOrNull { it.str("coverType") == kind }?.str("remoteUrl")?.ifBlank { null }
      ?: images.firstOrNull { it.str("coverType") == "poster" }?.str("remoteUrl")?.ifBlank { null }
      ?: return null
    if (!url.startsWith("http")) return null
    // TMDB serves full-size originals unless asked for a smaller copy.
    return url.replace("image.tmdb.org/t/p/original/", "image.tmdb.org/t/p/w342/")
  }

  private fun yearOf(raw: JSONObject, dateField: String? = null): Int? {
    raw.int("year")?.takeIf { it > 0 }?.let { return it }
    val year = dateField?.let { raw.str(it).take(4).toIntOrNull() }
    return year?.takeIf { it > 1800 }
  }

  private fun number(n: Int): String = NumberFormat.getIntegerInstance(Locale.US).format(n)

  private fun plural(n: Int, word: String): String = "${number(n)} $word${if (n == 1) "" else "s"}"

  fun defaultText(state: MediaState): String = when (state) {
    MediaState.HAVE -> "We have it"
    MediaState.PARTIAL -> "We have some of it"
    MediaState.WANTED -> "On the request list, but it hasn't downloaded yet"
    MediaState.NONE -> "Not on the request list yet"
  }

  private fun libraryId(raw: JSONObject): Int? = raw.int("id")?.takeIf { it > 0 }

  private fun movieItem(raw: JSONObject): MediaItem {
    val id = libraryId(raw)
    val hasFile = raw.optBoolean("hasFile") || (raw.int("movieFileId") ?: 0) > 0
    val runtime = raw.int("runtime") ?: 0
    val subtitle = listOf(
      if (runtime > 0) "${runtime / 60}h ${runtime % 60}m" else "",
      raw.str("studio")
    ).filter { it.isNotBlank() }.joinToString(" · ")
    val state = when {
      id == null -> MediaState.NONE
      hasFile -> MediaState.HAVE
      else -> MediaState.WANTED
    }
    return MediaItem(
      section = MediaSection.MOVIES,
      type = MediaType.MOVIE,
      key = "movie:${raw.int("tmdbId") ?: raw.str("title")}",
      title = raw.str("title").ifBlank { "Untitled" },
      year = yearOf(raw),
      subtitle = subtitle,
      overview = raw.str("overview"),
      posterUrl = poster(raw, "poster"),
      libraryId = id,
      state = state,
      stateText = defaultText(state),
      raw = raw
    )
  }

  private fun seriesItem(raw: JSONObject): MediaItem {
    val id = libraryId(raw)
    val stats = raw.optJSONObject("statistics")
    val seasons = stats?.int("seasonCount")
      ?: raw.optJSONArray("seasons").objects().count { (it.int("seasonNumber") ?: 0) > 0 }
    val files = stats?.int("episodeFileCount") ?: 0
    val episodes = stats?.int("episodeCount") ?: 0
    var state = MediaState.NONE
    var stateText: String? = null
    if (id != null) {
      when {
        files == 0 -> state = MediaState.WANTED
        files >= episodes -> {
          state = MediaState.HAVE
          stateText = "We have all ${plural(files, "episode")}"
        }
        else -> {
          state = MediaState.PARTIAL
          stateText = "We have ${number(files)} of ${plural(episodes, "episode")}"
        }
      }
    }
    return MediaItem(
      section = MediaSection.TV,
      type = MediaType.SERIES,
      key = "series:${raw.int("tvdbId") ?: raw.str("title")}",
      title = raw.str("title").ifBlank { "Untitled" },
      year = yearOf(raw),
      subtitle = listOf(raw.str("network"), if (seasons > 0) plural(seasons, "season") else "").filter { it.isNotBlank() }.joinToString(" · "),
      overview = raw.str("overview"),
      posterUrl = poster(raw, "poster"),
      libraryId = id,
      state = state,
      stateText = stateText ?: defaultText(state),
      raw = raw
    )
  }

  private fun musicState(id: Int?, raw: JSONObject, monitoredMatters: Boolean): Pair<MediaState, String> {
    if (id == null) return MediaState.NONE to defaultText(MediaState.NONE)
    val stats = raw.optJSONObject("statistics")
    val files = stats?.int("trackFileCount") ?: 0
    val tracks = stats?.int("trackCount") ?: 0
    return when {
      // An album of an artist on the server is listed even if nobody asked for it.
      files == 0 && monitoredMatters && !raw.optBoolean("monitored") -> MediaState.NONE to defaultText(MediaState.NONE)
      files == 0 -> MediaState.WANTED to defaultText(MediaState.WANTED)
      files >= tracks -> MediaState.HAVE to "We have all ${plural(files, "track")}"
      else -> MediaState.PARTIAL to "We have ${number(files)} of ${plural(tracks, "track")}"
    }
  }

  private fun artistItem(raw: JSONObject): MediaItem {
    val id = libraryId(raw)
    val (state, stateText) = musicState(id, raw, monitoredMatters = false)
    return MediaItem(
      section = MediaSection.MUSIC,
      type = MediaType.ARTIST,
      key = "artist:${raw.str("foreignArtistId").ifBlank { raw.str("artistName") }}",
      title = raw.str("artistName").ifBlank { "Unknown artist" },
      year = null,
      subtitle = listOf("Artist", raw.str("disambiguation")).filter { it.isNotBlank() }.joinToString(" · "),
      overview = raw.str("overview"),
      posterUrl = poster(raw, "poster"),
      libraryId = id,
      state = state,
      stateText = stateText,
      raw = raw
    )
  }

  private fun albumItem(raw: JSONObject): MediaItem {
    val id = libraryId(raw)
    val (state, stateText) = musicState(id, raw, monitoredMatters = true)
    val artist = raw.optJSONObject("artist")
    return MediaItem(
      section = MediaSection.MUSIC,
      type = MediaType.ALBUM,
      key = "album:${raw.str("foreignAlbumId").ifBlank { raw.str("title") }}",
      title = raw.str("title").ifBlank { "Untitled" },
      year = yearOf(raw, "releaseDate"),
      subtitle = listOf(raw.str("albumType").ifBlank { "Album" }, artist?.str("artistName") ?: "").filter { it.isNotBlank() }.joinToString(" · "),
      overview = raw.str("overview"),
      posterUrl = poster(raw, "cover"),
      libraryId = id,
      state = state,
      stateText = stateText,
      raw = raw
    )
  }

  private fun parse(type: MediaType, raw: JSONObject): MediaItem = when (type) {
    MediaType.MOVIE -> movieItem(raw)
    MediaType.SERIES -> seriesItem(raw)
    MediaType.ARTIST -> artistItem(raw)
    MediaType.ALBUM -> albumItem(raw)
  }

  @WorkerThread
  @Throws(MediaException::class)
  fun search(section: MediaSection, term: String): List<MediaItem> {
    val q = URLEncoder.encode(term.trim(), "UTF-8").replace("+", "%20")
    if (q.isEmpty()) return emptyList()
    val items = when (section) {
      MediaSection.MOVIES -> get(section, "/movie/lookup?term=$q").objects().map(::movieItem)
      MediaSection.TV -> get(section, "/series/lookup?term=$q").objects().map(::seriesItem)
      MediaSection.MUSIC -> get(section, "/search?term=$q").objects().mapNotNull { result ->
        result.optJSONObject("artist")?.let(::artistItem) ?: result.optJSONObject("album")?.let(::albumItem)
      }
    }.distinctBy { it.key }.take(MAX_RESULTS)

    // Search results don't carry episode or track counts: look those up for what's on the server.
    return items.map { item ->
      if (item.libraryId != null && item.type != MediaType.MOVIE) {
        try {
          details(item)
        } catch (e: MediaException) {
          item
        }
      } else {
        item
      }
    }
  }

  /** [item] with its library state read again from the server. */
  @WorkerThread
  @Throws(MediaException::class)
  fun details(item: MediaItem): MediaItem {
    val id = item.libraryId ?: return item
    val path = when (item.type) {
      MediaType.MOVIE -> "/movie/"
      MediaType.SERIES -> "/series/"
      MediaType.ARTIST -> "/artist/"
      MediaType.ALBUM -> "/album/"
    }
    val raw = get(item.section, "$path$id") as? JSONObject ?: return item
    // Keep search-result fields the library record lacks (the album's artist, posters).
    val merged = JSONObject(item.raw.toString())
    raw.keys().forEach { merged.put(it, raw.get(it)) }
    val fresh = parse(item.type, merged)
    return fresh.copy(
      key = item.key,
      posterUrl = fresh.posterUrl ?: item.posterUrl,
      subtitle = fresh.subtitle.ifBlank { item.subtitle }
    )
  }

  private class Defaults(val qualityProfileId: Int, val rootFolderPath: String, val metadataProfileId: Int?)

  private fun defaults(section: MediaSection): Defaults {
    val profiles = get(section, "/qualityprofile").objects()
    val roots = get(section, "/rootfolder").objects()
    val profile = profiles.firstOrNull { it.str("name") == PREFERRED_QUALITY } ?: profiles.firstOrNull()
    val root = roots.firstOrNull { it.str("path").trimEnd('/') == section.preferredRoot } ?: roots.firstOrNull()
    if (profile == null || root == null) {
      throw MediaException("${section.host} has no quality profile or folder set up.")
    }
    val metadata = if (section == MediaSection.MUSIC) {
      val all = get(section, "/metadataprofile").objects()
      (all.firstOrNull { it.str("name") == PREFERRED_METADATA } ?: all.firstOrNull())?.int("id") ?: 1
    } else {
      null
    }
    return Defaults(profile.int("id") ?: 1, root.str("path"), metadata)
  }

  private fun withoutId(raw: JSONObject): JSONObject = JSONObject(raw.toString()).apply { remove("id") }

  private fun command(section: MediaSection, body: JSONObject) {
    call(section, section.apiKey, "POST", "/command", body)
  }

  /** Adds [item] with the default settings; with [searchNow] the server also starts looking for it. */
  @WorkerThread
  @Throws(MediaException::class)
  fun add(item: MediaItem, searchNow: Boolean): MediaItem {
    val section = item.section
    val raw = item.raw

    if (item.libraryId != null) {
      // Already there: only an album of a known artist can be "not requested"; ask for it.
      if (item.type == MediaType.ALBUM && item.state == MediaState.NONE) {
        call(section, section.apiKey, "PUT", "/album/monitor", JSONObject().put("albumIds", JSONArray().put(item.libraryId)).put("monitored", true))
      }
      if (searchNow) searchExisting(item)
      return details(item)
    }

    val d = defaults(section)
    val body: JSONObject
    val path: String
    when (item.type) {
      MediaType.MOVIE -> {
        path = "/movie"
        body = withoutId(raw)
          .put("qualityProfileId", d.qualityProfileId)
          .put("rootFolderPath", d.rootFolderPath)
          .put("monitored", true)
          .put("minimumAvailability", "released")
          .put("addOptions", JSONObject().put("monitor", "movieOnly").put("searchForMovie", searchNow))
      }
      MediaType.SERIES -> {
        path = "/series"
        body = withoutId(raw)
          .put("qualityProfileId", d.qualityProfileId)
          .put("languageProfileId", 1)
          .put("rootFolderPath", d.rootFolderPath)
          .put("seasonFolder", true)
          .put("monitored", true)
          .put("seriesType", "standard")
          .put("monitorNewItems", "all")
          .put(
            "addOptions",
            JSONObject()
              .put("monitor", "all")
              .put("searchForMissingEpisodes", searchNow)
              .put("searchForCutoffUnmetEpisodes", false)
          )
      }
      MediaType.ARTIST -> {
        path = "/artist"
        body = withoutId(raw)
          .put("qualityProfileId", d.qualityProfileId)
          .put("metadataProfileId", d.metadataProfileId)
          .put("rootFolderPath", d.rootFolderPath)
          .put("monitored", true)
          .put("monitorNewItems", "all")
          .put("addOptions", JSONObject().put("monitor", "all").put("searchForMissingAlbums", searchNow))
      }
      MediaType.ALBUM -> {
        // Like Lidarr's own "add album": the artist comes along, but only this album is asked for.
        path = "/album"
        val artist = raw.optJSONObject("artist") ?: JSONObject()
        val artistBody = if (libraryId(artist) != null) {
          artist
        } else {
          withoutId(artist)
            .put("qualityProfileId", d.qualityProfileId)
            .put("metadataProfileId", d.metadataProfileId)
            .put("rootFolderPath", d.rootFolderPath)
            .put("monitored", true)
            .put("monitorNewItems", "none")
            .put("addOptions", JSONObject().put("monitor", "none").put("searchForMissingAlbums", false))
        }
        body = withoutId(raw)
          .put("monitored", true)
          .put("addOptions", JSONObject().put("searchForNewAlbum", searchNow))
          .put("artist", artistBody)
      }
    }

    val added = call(section, section.apiKey, "POST", path, body) as? JSONObject
    val next = item.copy(libraryId = added?.let(::libraryId), state = MediaState.WANTED, stateText = defaultText(MediaState.WANTED))
    return try {
      details(next)
    } catch (e: MediaException) {
      next
    }
  }

  private fun searchExisting(item: MediaItem) {
    val id = item.libraryId ?: return
    val body = when (item.type) {
      MediaType.MOVIE -> JSONObject().put("name", "MoviesSearch").put("movieIds", JSONArray().put(id))
      MediaType.SERIES -> JSONObject().put("name", "SeriesSearch").put("seriesId", id)
      MediaType.ARTIST -> JSONObject().put("name", "ArtistSearch").put("artistId", id)
      MediaType.ALBUM -> JSONObject().put("name", "AlbumSearch").put("albumIds", JSONArray().put(id))
    }
    command(item.section, body)
  }

  /** "Search now" for something already on the request list (adds it first if it isn't). Returns its new state. */
  @WorkerThread
  @Throws(MediaException::class)
  fun searchNow(item: MediaItem): MediaItem {
    if (item.libraryId == null || (item.type == MediaType.ALBUM && item.state == MediaState.NONE)) {
      return add(item, searchNow = true)
    }
    searchExisting(item)
    return details(item)
  }
}
