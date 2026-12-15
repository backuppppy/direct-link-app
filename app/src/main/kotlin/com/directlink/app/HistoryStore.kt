package com.directlink.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One saved extraction: the link the user gave, what came back, and when. */
data class HistoryEntry(
    val source: String,
    val title: String?,
    val links: List<DirectLink>,
    val error: String?,
    val time: Long,
)

/**
 * Keeps past extractions on the device only, in a small JSON file in the app's private storage.
 * Newest first. The same source link keeps one entry, moved to the top when extracted again.
 */
object HistoryStore {
    private const val MAX_ENTRIES = 300
    private const val FILE = "history.json"
    private val lock = Any()

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    fun load(ctx: Context): List<HistoryEntry> = synchronized(lock) {
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i -> fromJson(arr.optJSONObject(i)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(ctx: Context, result: LinkResult) = synchronized(lock) {
        val entry = when (result) {
            is LinkResult.Success -> HistoryEntry(result.source, result.title, result.links, null, now())
            is LinkResult.Failure -> HistoryEntry(result.source, null, emptyList(), result.message, now())
        }
        val list = load(ctx).toMutableList()
        // A failed retry shouldn't wipe out links that worked before for the same source.
        val old = list.firstOrNull { it.source == entry.source }
        val keep = if (entry.error != null && old != null && old.error == null) {
            old.copy(time = entry.time)
        } else entry
        list.removeAll { it.source == entry.source }
        list.add(0, keep)
        save(ctx, list.take(MAX_ENTRIES))
    }

    fun remove(ctx: Context, source: String) = synchronized(lock) {
        save(ctx, load(ctx).filterNot { it.source == source })
    }

    fun clear(ctx: Context) = synchronized(lock) { file(ctx).delete() }

    private fun now() = System.currentTimeMillis()

    private fun save(ctx: Context, list: List<HistoryEntry>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        val f = file(ctx)
        val tmp = File(f.parentFile, "$FILE.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(f)) {
            f.writeText(arr.toString())
            tmp.delete()
        }
    }

    private fun toJson(e: HistoryEntry) = JSONObject().apply {
        put("source", e.source)
        e.title?.let { put("title", it) }
        e.error?.let { put("error", it) }
        put("time", e.time)
        put("links", JSONArray().apply {
            e.links.forEach { put(JSONObject().put("label", it.label).put("url", it.url)) }
        })
    }

    private fun fromJson(o: JSONObject?): HistoryEntry? {
        if (o == null) return null
        val source = o.optString("source").takeIf { it.isNotBlank() } ?: return null
        val arr = o.optJSONArray("links") ?: JSONArray()
        val links = (0 until arr.length()).mapNotNull { i ->
            val l = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = l.optString("url").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            DirectLink(l.optString("label"), url)
        }
        return HistoryEntry(
            source = source,
            title = o.optString("title").takeIf { it.isNotBlank() },
            links = links,
            error = o.optString("error").takeIf { it.isNotBlank() },
            time = o.optLong("time"),
        )
    }
}
