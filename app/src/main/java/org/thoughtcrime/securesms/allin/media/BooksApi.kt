package org.thoughtcrime.securesms.allin.media

import androidx.annotation.WorkerThread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.keyvalue.SignalStore
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** One file a book search found (a LibGen record, through Shelfmark). */
data class BookRelease(
  val sourceId: String,
  val title: String,
  val author: String,
  val format: String,
  val size: String,
  val language: String,
  /** Shelfmark's own record, sent back when asking for it. */
  val raw: JSONObject
)

/** A book this device asked for, as kept in [org.thoughtcrime.securesms.keyvalue.MediaValues.bookRequests]. */
data class BookRequest(val id: String, val title: String, val author: String, val format: String, val requestedAt: Long)

/** Shelfmark's state of one download. */
data class BookStatus(val state: String, val progress: Int?, val message: String)

/**
 * AllIn: the Books tab. Searches LibGen through Jason's Shelfmark (books2.jason.ky), and asks Shelfmark to fetch the
 * chosen file into the family's book library. Shelfmark sits behind the family Google sign-in (the same
 * _library_auth cookie as the other media sites, no API key) and has no accounts of its own, so this device keeps
 * its own list of what it asked for. Same logic as the Windows app's app/allin/BooksApi.main.ts.
 */
object BooksApi {
  private val TAG = Log.tag(BooksApi::class.java)

  const val BASE_URL = "https://books2.jason.ky"
  const val HOST = "books2.jason.ky"
  private const val USER_AGENT = "OhanaMessenger/1.0"
  private const val SIGN_IN_COOKIE = "_library_auth"
  private const val MAX_REQUESTS_KEPT = 200

  val FORMATS = listOf("epub", "mobi", "azw3", "pdf")
  val LANGUAGES = listOf("en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "any" to "Any language")
  const val DEFAULT_FORMAT = "epub"
  const val DEFAULT_LANGUAGE = "en"

  private val client: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      // A LibGen search through Shelfmark usually takes a few seconds, but can take up to a minute.
      .readTimeout(90, TimeUnit.SECONDS)
      .followRedirects(false)
      .build()
  }

  fun cookieHeader(): String? = MediaApi.signInCookie()?.let { "$SIGN_IN_COOKIE=$it" }

  private fun call(method: String, path: String, body: JSONObject? = null, requester: String = ""): Any? {
    val cookie = cookieHeader() ?: throw MediaException("Sign in with Google first.")
    val request = Request.Builder()
      .url("$BASE_URL$path")
      .header("Cookie", cookie)
      .header("Accept", "application/json")
      .header("User-Agent", USER_AGENT)
      .apply { if (requester.isNotEmpty()) header("X-Ohana-Requester", requester) }
      .method(method, body?.toString()?.toRequestBody("application/json".toMediaType()))
      .build()
    try {
      client.newCall(request).execute().use { response ->
        // The gate answers a missing sign-in or missing access with a redirect to my.jason.ky.
        if (response.isRedirect) throw MediaException("$HOST needs you to sign in again (or this account has no access to books).")
        val text = response.body.string()
        val json: Any? = try {
          if (text.isBlank()) null else org.json.JSONTokener(text).nextValue()
        } catch (e: JSONException) {
          null
        }
        if (!response.isSuccessful) {
          val error = (json as? JSONObject)?.optString("error")?.ifBlank { null }
          throw MediaException(error ?: "$HOST answered with an error (${response.code}).")
        }
        return json
      }
    } catch (e: IOException) {
      throw MediaException("Can't reach $HOST. Check the internet connection.", e)
    }
  }

  private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

  /** LibGen lists ISBNs and its own ids after the title ("Title 0593135202; 9780593135204 b f 2653664"). */
  fun cleanTitle(title: String): String {
    return title
      .replace(Regex("""\s+(?:[0-9Xx-]{10,17}[;,]?\s*)+(?:\s*b\s+[a-z]\s+\d+)?\s*$"""), "")
      .replace(Regex("""\s+b\s+[a-z]\s+\d+\s*$"""), "")
      .trim()
      .ifBlank { title.trim() }
  }

  /** Searches LibGen for [term]; [format] and [language] narrow it ("any" = no language filter). */
  @WorkerThread
  @Throws(MediaException::class)
  fun search(term: String, format: String, language: String): List<BookRelease> {
    val query = term.trim()
    if (query.isEmpty()) return emptyList()
    var path = "/api/releases?source=libgen&content_type=ebook&query=${enc(query)}&format=${enc(format)}"
    if (language != "any") path += "&lang=${enc(language)}"
    val releases = (call("GET", path) as? JSONObject)?.optJSONArray("releases") ?: JSONArray()
    return (0 until releases.length()).mapNotNull { releases.optJSONObject(it) }.map { r ->
      val extra = r.optJSONObject("extra") ?: JSONObject()
      BookRelease(
        sourceId = r.optString("source_id"),
        title = cleanTitle(r.optString("title")),
        author = extra.optString("author").trim().trimEnd(',').trim(),
        format = r.optString("format"),
        size = r.optString("size"),
        language = r.optString("language"),
        raw = r
      )
      // LibGen's language filter lets a few others through.
    }.filter { it.sourceId.isNotBlank() && (language == "any" || it.language.isBlank() || it.language == language) }
      // The list on screen needs every id once.
      .distinctBy { it.sourceId }
  }

  /**
   * Asks Shelfmark to fetch [release] into the library, and remembers it on this device. The gate in front of Shelfmark
   * reads X-Ohana-Requester (this account's Signal number) and has Jarvis tell them when the book is there; that also
   * works for a book somebody already asked for, which Shelfmark itself refuses. Returns what to tell the person.
   */
  @WorkerThread
  @Throws(MediaException::class)
  fun request(release: BookRelease): String {
    val body = JSONObject(release.raw.toString())
      .put("title", release.title)
      .put("content_type", "ebook")
    if (release.author.isNotBlank()) body.put("author", release.author)
    val digits = MediaApi.myDigits().takeIf { it.length >= 8 }.orEmpty()
    val have = try {
      state(release.sourceId) == "complete"
    } catch (e: MediaException) {
      false
    }
    // Something we have isn't downloaded again; it only goes on this device's list.
    var already = have
    if (!have) {
      try {
        call("POST", "/api/releases/download", body, digits)
      } catch (e: MediaException) {
        if (e.message?.contains(Regex("already in (the )?(download )?queue", RegexOption.IGNORE_CASE)) != true) throw e
        already = true
      }
    }
    val list = requests().filter { it.id != release.sourceId }.toMutableList()
    list.add(0, BookRequest(release.sourceId, release.title, release.author, release.format, System.currentTimeMillis()))
    save(list.take(MAX_REQUESTS_KEPT))
    if (!already) return "Asked for it. It usually arrives in a few minutes: see Requests."
    return if (have) {
      "It's already in the library. You can download it under Requests."
    } else {
      "It's already on its way. Jarvis sends you a Signal message when it's there."
    }
  }

  /**
   * Shelfmark's state of one file, also when it finished long ago: the snapshot adds its last 200 downloads, which
   * /api/status forgets after an hour. null = nobody asked for it lately.
   */
  @WorkerThread
  @Throws(MediaException::class)
  fun state(id: String): String? {
    val status = (call("GET", "/api/activity/snapshot") as? JSONObject)?.optJSONObject("status") ?: return null
    return status.keys().asSequence().firstOrNull { status.optJSONObject(it)?.has(id) == true }
  }

  fun requests(): List<BookRequest> {
    return try {
      val array = JSONArray(SignalStore.media.bookRequests)
      (0 until array.length()).mapNotNull { array.optJSONObject(it) }.map {
        BookRequest(it.optString("id"), it.optString("title"), it.optString("author"), it.optString("format"), it.optLong("at"))
      }.filter { it.id.isNotBlank() }
    } catch (e: JSONException) {
      emptyList()
    }
  }

  private fun save(list: List<BookRequest>) {
    val array = JSONArray()
    list.forEach {
      array.put(JSONObject().put("id", it.id).put("title", it.title).put("author", it.author).put("format", it.format).put("at", it.requestedAt))
    }
    SignalStore.media.bookRequests = array.toString()
  }

  /** Shelfmark's download states by id (queued, resolving, locating, downloading, complete, error, cancelled). */
  @WorkerThread
  @Throws(MediaException::class)
  fun statuses(): Map<String, BookStatus> {
    val status = call("GET", "/api/status") as? JSONObject ?: return emptyMap()
    val result = mutableMapOf<String, BookStatus>()
    for (state in status.keys()) {
      val group = status.optJSONObject(state) ?: continue
      for (id in group.keys()) {
        val task = group.optJSONObject(id) ?: continue
        val progress = if (task.has("progress") && !task.isNull("progress")) task.optDouble("progress").toInt() else null
        result[id] = BookStatus(state, progress, task.optString("status_message"))
      }
    }
    return result
  }

  /** Where the finished file can be downloaded from (needs the sign-in cookie). */
  fun fileUrl(id: String): String = "$BASE_URL/api/localdownload?id=${enc(id)}"

  fun fileName(request: BookRequest): String {
    val name = listOf(request.author, request.title).filter { it.isNotBlank() }.joinToString(" - ")
    return name.replace(Regex("""[\\/:*?"<>|]"""), "").take(120).ifBlank { "book" } + "." + request.format.ifBlank { "epub" }
  }
}
