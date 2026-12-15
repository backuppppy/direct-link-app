package com.directlink.app

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import io.sentry.Sentry
import org.json.JSONObject
import java.net.URI

data class DirectLink(val label: String, val url: String)

sealed class LinkResult {
    abstract val source: String

    data class Success(
        override val source: String,
        val title: String,
        val links: List<DirectLink>,
    ) : LinkResult()

    data class Failure(
        override val source: String,
        val message: String,
    ) : LinkResult()
}

object LinkExtractor {

    private val urlRegex = Regex("""https?://[^\s<>"']+""")

    /** Pulls every http(s) link out of free text: one per line, space separated, or mixed with words. */
    fun findUrls(text: String): List<String> =
        urlRegex.findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ')', ']', '}', '>', '!', '?') }
            .filter { it.length > "https://".length }
            .distinct()
            .toList()

    /**
     * Asks yt-dlp for the media info of [url] without downloading anything and
     * returns the direct link(s). A playlist returns one result per item.
     * Must run off the main thread.
     */
    fun extract(url: String, processId: String? = null): List<LinkResult> {
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-json")
            // "b" = best single file that has both video and audio.
            // If a site has none, fall back to separate best video + best audio links.
            addOption("-f", "b/bv*+ba")
            addOption("--no-warnings")
            addOption("--ignore-errors")
            addOption("--playlist-end", 50)
        }
        return try {
            val response = YoutubeDL.execute(request, processId, null)
            val results = response.out.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("{") }
                .mapNotNull { parseLine(url, it) }
                .toList()
            if (results.isNotEmpty()) {
                results
            } else {
                val msg = cleanError(response.err).ifBlank { "לא נמצא קישור ישיר" }
                report(url, RuntimeException(msg))
                listOf(LinkResult.Failure(url, msg))
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            listOf(LinkResult.Failure(url, "בוטל"))
        } catch (e: YoutubeDL.CanceledException) {
            listOf(LinkResult.Failure(url, "בוטל"))
        } catch (e: Exception) {
            report(url, e)
            listOf(LinkResult.Failure(url, cleanError(e.message).ifBlank { e.javaClass.simpleName }))
        }
    }

    private fun parseLine(source: String, line: String): LinkResult? {
        val json = try {
            JSONObject(line)
        } catch (e: Exception) {
            return null
        }
        val title = json.str("title") ?: json.str("webpage_url") ?: source
        val itemSource = json.str("webpage_url") ?: source
        val links = mutableListOf<DirectLink>()

        val mainUrl = json.str("url")
        if (mainUrl != null) {
            links += DirectLink(formatLabel(json), mainUrl)
        } else {
            val requested = json.optJSONArray("requested_formats")
            if (requested != null) {
                for (i in 0 until requested.length()) {
                    val f = requested.optJSONObject(i) ?: continue
                    val u = f.str("url") ?: continue
                    val kind = when {
                        f.str("vcodec").let { it != null && it != "none" } &&
                            f.str("acodec").let { it == null || it == "none" } -> "וידאו בלבד"
                        f.str("acodec").let { it != null && it != "none" } &&
                            f.str("vcodec").let { it == null || it == "none" } -> "אודיו בלבד"
                        else -> "קובץ"
                    }
                    links += DirectLink("$kind · ${formatLabel(f)}", u)
                }
            }
        }
        return if (links.isEmpty()) {
            LinkResult.Failure(itemSource, "yt-dlp לא החזיר קישור ישיר לפריט הזה")
        } else {
            LinkResult.Success(itemSource, title, links)
        }
    }

    private fun formatLabel(f: JSONObject): String = listOfNotNull(
        f.str("ext"),
        f.str("resolution") ?: f.optInt("height", 0).takeIf { it > 0 }?.let { "${it}p" },
        f.str("protocol")?.takeIf { it.contains("m3u8") || it.contains("dash") }?.let { "סטרים $it" },
    ).joinToString(" ").ifBlank { "קישור" }

    /** yt-dlp writes errors as "ERROR: ..." lines on stderr; keep only those. */
    private fun cleanError(text: String?): String {
        if (text.isNullOrBlank()) return ""
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val errors = lines.filter { it.startsWith("ERROR:") }.map { it.removePrefix("ERROR:").trim() }
        return (errors.ifEmpty { lines.takeLast(1) }).joinToString("\n").take(500)
    }

    fun report(url: String, e: Throwable) {
        val host = try { URI(url).host ?: "" } catch (_: Exception) { "" }
        Sentry.captureException(e) { scope ->
            scope.setTag("site", host)
            scope.setExtra("url", url)
        }
    }

    private fun JSONObject.str(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
}
