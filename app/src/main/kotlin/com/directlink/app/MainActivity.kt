package com.directlink.app

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.yausername.youtubedl_android.YoutubeDL
import io.sentry.Sentry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

class MainActivity : Activity() {

    companion object {
        /** Max time for one link before it is shown as an error. */
        private const val LINK_TIMEOUT_MS = 180_000L
    }

    private val scope = MainScope()
    private var job: Job? = null
    @Volatile private var currentProcessId: String? = null

    private lateinit var input: EditText
    private lateinit var goButton: Button
    private lateinit var status: TextView
    private lateinit var results: LinearLayout
    private lateinit var copyAllButton: Button
    private lateinit var versionText: TextView
    private lateinit var appUpdateButton: Button
    private lateinit var historyList: LinearLayout
    private lateinit var resultsTab: Button
    private lateinit var historyTab: Button
    private lateinit var scroll: ScrollView
    private var showingHistory = false

    private val allLinks = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Own title line instead of the system action bar, which covered the text box on Android 15.
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(buildUi())
        refreshVersion()
        if (savedInstanceState == null) handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    override fun onDestroy() {
        cancelRun()
        scope.cancel()
        super.onDestroy()
    }

    /** A link shared from another app ("Share" menu) goes straight into the box and runs. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        input.setText(text)
        start()
    }

    private fun start() {
        val urls = LinkExtractor.findUrls(input.text.toString())
        if (urls.isEmpty()) {
            status.text = "לא מצאתי קישור. הדביקו קישור שמתחיל ב-http או https."
            return
        }
        cancelRun()
        showHistory(false)
        results.removeAllViews()
        allLinks.clear()
        copyAllButton.visibility = View.GONE
        setRunning(true)

        job = scope.launch {
            try {
                status.text = "מכין את המנוע…"
                val ready = (application as App).engineReady.await()
                ready.exceptionOrNull()?.let {
                    status.text = "המנוע לא עלה: ${it.message}"
                    return@launch
                }
                var ok = 0
                urls.forEachIndexed { i, url ->
                    status.text = "מוציא קישור ${i + 1} מתוך ${urls.size}…"
                    val pid = UUID.randomUUID().toString()
                    currentProcessId = pid
                    val items = withTimeoutOrNull(LINK_TIMEOUT_MS) {
                        runInterruptible(Dispatchers.IO) { LinkExtractor.extract(url, pid) }
                    } ?: run {
                        // Timed out: stop yt-dlp and show it as an error on this link's card.
                        withContext(Dispatchers.IO) { YoutubeDL.destroyProcessById(pid) }
                        val msg = "לא התקבלה תשובה תוך ${LINK_TIMEOUT_MS / 60_000} דקות"
                        LinkExtractor.report(url, RuntimeException("Timeout: $msg"))
                        listOf(LinkResult.Failure(url, msg))
                    }
                    currentProcessId = null
                    withContext(Dispatchers.IO) {
                        items.forEach { HistoryStore.add(applicationContext, it) }
                    }
                    items.forEach { item ->
                        results.addView(resultCard(item))
                        if (item is LinkResult.Success) {
                            ok++
                            allLinks += item.links.map { it.url }
                        }
                    }
                }
                status.text = "סיימתי: $ok הצליחו מתוך ${results.childCount}."
                copyAllButton.visibility = if (allLinks.isNotEmpty()) View.VISIBLE else View.GONE
            } finally {
                setRunning(false)
            }
        }
    }

    /** Stops the current run and the yt-dlp process behind it. */
    private fun cancelRun() {
        val running = job?.isActive == true
        job?.cancel()
        currentProcessId?.let { pid ->
            Thread { YoutubeDL.destroyProcessById(pid) }.start()
        }
        currentProcessId = null
        if (running) {
            status.text = "בוטל."
            copyAllButton.visibility = if (allLinks.isNotEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun setRunning(running: Boolean) {
        goButton.text = if (running) "בטל" else "הוצא קישורים"
    }

    private fun updateYtDlp(button: Button) {
        button.isEnabled = false
        versionText.text = "מעדכן את yt-dlp…"
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                try {
                    (application as App).engineReady.await().getOrThrow()
                    when (YoutubeDL.updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)) {
                        YoutubeDL.UpdateStatus.DONE -> "yt-dlp עודכן."
                        YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "yt-dlp כבר בגרסה האחרונה."
                        null -> "העדכון לא החזיר תשובה."
                    }
                } catch (e: Exception) {
                    Sentry.captureException(e)
                    "העדכון נכשל: ${e.message}"
                }
            }
            button.isEnabled = true
            refreshVersion(msg)
        }
    }

    // ---------- In-app update of this app ----------

    private fun checkAppUpdate() {
        appUpdateButton.isEnabled = false
        appUpdateButton.text = "בודק עדכון…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { AppUpdater.check() }
            appUpdateButton.isEnabled = true
            appUpdateButton.text = "בדוק עדכון לאפליקציה"
            when (result) {
                is UpdateCheck.UpToDate ->
                    toast("יש לך את הגרסה האחרונה (${BuildConfig.VERSION_NAME})")
                is UpdateCheck.Failed -> {
                    Sentry.captureMessage("App update check failed: ${result.message}")
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("בדיקת עדכון נכשלה")
                        .setMessage(result.message)
                        .setPositiveButton("סגור", null)
                        .show()
                }
                is UpdateCheck.Available -> {
                    val mb = result.release.sizeBytes / (1024 * 1024)
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("גרסה ${result.release.version} זמינה")
                        .setMessage("הגרסה שלך: ${BuildConfig.VERSION_NAME}. להוריד ולהתקין? (${mb}MB)")
                        .setPositiveButton("עדכן") { _, _ -> downloadAndInstall(result.release) }
                        .setNegativeButton("לא עכשיו", null)
                        .show()
                }
            }
        }
    }

    private fun downloadAndInstall(release: AppRelease) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("צריך אישור התקנה")
                .setMessage("כדי לעדכן מתוך האפליקציה, אפשרו לה להתקין אפליקציות, ואז לחצו שוב על בדיקת עדכון.")
                .setPositiveButton("לפתוח הגדרות") { _, _ ->
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                    )
                }
                .setNegativeButton("ביטול", null)
                .show()
            return
        }
        appUpdateButton.isEnabled = false
        scope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    AppUpdater.download(applicationContext, release) { p ->
                        runOnUiThread { appUpdateButton.text = "מוריד עדכון… $p%" }
                    }
                }
                appUpdateButton.text = "פותח התקנה…"
                withContext(Dispatchers.IO) { AppUpdater.install(applicationContext, apk) }
            } catch (e: Exception) {
                Sentry.captureException(e)
                toast("העדכון נכשל: ${e.message}")
            } finally {
                appUpdateButton.isEnabled = true
                appUpdateButton.text = "בדוק עדכון לאפליקציה"
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun refreshVersion(prefix: String? = null) {
        val v = YoutubeDL.versionName(applicationContext) ?: YoutubeDL.version(applicationContext)
        val line = if (v != null) "גרסת yt-dlp: $v" else "גרסת yt-dlp: המובנית באפליקציה"
        versionText.text = listOfNotNull(prefix, line).joinToString("\n")
    }

    private fun copy(text: String, what: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText(what, text))
        Toast.makeText(this, "$what הועתק", Toast.LENGTH_SHORT).show()
    }

    // ---------- History ----------

    private fun showHistory(show: Boolean) {
        showingHistory = show
        results.visibility = if (show) View.GONE else View.VISIBLE
        historyList.visibility = if (show) View.VISIBLE else View.GONE
        copyAllButton.visibility =
            if (!show && allLinks.isNotEmpty() && job?.isActive != true) View.VISIBLE else View.GONE
        styleTabs()
        if (show) renderHistory()
        scroll.scrollTo(0, 0)
    }

    private fun styleTabs() {
        resultsTab.setTypeface(null, if (showingHistory) Typeface.NORMAL else Typeface.BOLD)
        historyTab.setTypeface(null, if (showingHistory) Typeface.BOLD else Typeface.NORMAL)
        resultsTab.isEnabled = showingHistory
        historyTab.isEnabled = !showingHistory
    }

    private fun renderHistory() {
        scope.launch {
            val entries = withContext(Dispatchers.IO) { HistoryStore.load(applicationContext) }
            historyList.removeAllViews()
            if (entries.isEmpty()) {
                historyList.addView(TextView(this@MainActivity).apply {
                    text = "אין עדיין היסטוריה. כל קישור שתוציאו יישמר כאן, רק בטלפון שלכם."
                    setPadding(0, dp(12), 0, 0)
                })
                return@launch
            }
            val header = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(this@MainActivity).apply {
                text = "${entries.size} קישורים שמורים. קישור ישיר פג אחרי כמה שעות; אם הוא לא נפתח, לחצו \"הוצא שוב\"."
                textSize = 12f
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            header.addView(Button(this@MainActivity).apply {
                text = "נקה הכל"
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("למחוק את כל ההיסטוריה?")
                        .setMessage("${entries.size} רשומות יימחקו מהטלפון.")
                        .setPositiveButton("מחק") { _, _ ->
                            scope.launch {
                                withContext(Dispatchers.IO) { HistoryStore.clear(applicationContext) }
                                renderHistory()
                            }
                        }
                        .setNegativeButton("ביטול", null)
                        .show()
                }
            })
            historyList.addView(header)
            entries.forEach { historyList.addView(historyCard(it)) }
        }
    }

    private fun historyCard(e: HistoryEntry): View {
        val card = cardContainer()
        card.addView(TextView(this).apply {
            text = e.title ?: e.source
            setTypeface(typeface, Typeface.BOLD)
            textSize = 15f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        val ago = DateUtils.getRelativeTimeSpanString(e.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        val date = DateUtils.formatDateTime(
            this, e.time,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_NUMERIC_DATE
        )
        card.addView(TextView(this).apply {
            text = "$date · $ago"
            textSize = 12f
        })
        if (e.title != null) card.addView(ltrSmall(e.source))
        if (e.error != null) {
            card.addView(TextView(this).apply {
                text = "שגיאה: ${e.error}"
                setTextColor(Color.parseColor("#C62828"))
                setPadding(0, dp(6), 0, 0)
            })
        }
        e.links.forEach { link ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, 0)
            }
            row.addView(TextView(this).apply { text = link.label }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(Button(this).apply {
                text = "העתק"
                setOnClickListener { copy(link.url, "הקישור") }
            })
            card.addView(row)
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(Button(this).apply {
            text = "הוצא שוב"
            setOnClickListener {
                input.setText(e.source)
                start()
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
        actions.addView(Button(this).apply {
            text = "העתק מקור"
            setOnClickListener { copy(e.source, "הקישור המקורי") }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
        actions.addView(Button(this).apply {
            text = "מחק"
            setOnClickListener {
                scope.launch {
                    withContext(Dispatchers.IO) { HistoryStore.remove(applicationContext, e.source) }
                    renderHistory()
                }
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        card.addView(actions)
        return card
    }

    private fun cardContainer() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setStroke(dp(1), Color.parseColor("#888888"))
        }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
    }

    private fun ltrSmall(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        textDirection = View.TEXT_DIRECTION_LTR
    }

    // ---------- UI, built in code ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        // Android 15+ draws the app edge to edge: keep content clear of the status bar,
        // the navigation bar and the keyboard.
        if (Build.VERSION.SDK_INT >= 30) {
            val base = dp(16)
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
                )
                v.setPadding(base + bars.left, base + bars.top, base + bars.right, base + bars.bottom)
                insets
            }
        }

        root.addView(TextView(this).apply {
            text = "קישור ישיר"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "גרסה ${BuildConfig.VERSION_NAME} (בנייה ${BuildConfig.BUILD_NUMBER}, ${BuildConfig.GIT_SHA})"
            textSize = 12f
            setPadding(0, 0, 0, dp(8))
        })

        input = EditText(this).apply {
            hint = "הדביקו קישור אחד או כמה, בשורות נפרדות או עם רווח"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_VARIATION_URI
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
        }
        root.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        goButton = Button(this).apply {
            text = "הוצא קישורים"
            setOnClickListener { if (job?.isActive == true) cancelRun() else start() }
        }
        val paste = Button(this).apply {
            text = "הדבק"
            setOnClickListener {
                val clip = getSystemService(ClipboardManager::class.java).primaryClip
                val t = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@MainActivity)
                if (!t.isNullOrBlank()) {
                    val cur = input.text.toString()
                    input.setText(if (cur.isBlank()) t else "$cur\n$t")
                }
            }
        }
        val clear = Button(this).apply {
            text = "נקה"
            setOnClickListener {
                cancelRun()
                input.setText("")
                results.removeAllViews()
                allLinks.clear()
                copyAllButton.visibility = View.GONE
                status.text = ""
                showHistory(false)
            }
        }
        val weight = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        row.addView(goButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
        row.addView(paste, weight)
        row.addView(clear, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(row)

        status = TextView(this).apply { setPadding(0, dp(8), 0, dp(8)) }
        root.addView(status)

        copyAllButton = Button(this).apply {
            text = "העתק את כל הקישורים"
            visibility = View.GONE
            setOnClickListener { copy(allLinks.joinToString("\n"), "כל הקישורים") }
        }
        root.addView(copyAllButton)

        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        resultsTab = Button(this).apply {
            text = "תוצאות"
            setOnClickListener { showHistory(false) }
        }
        historyTab = Button(this).apply {
            text = "היסטוריה"
            setOnClickListener { showHistory(true) }
        }
        tabs.addView(resultsTab, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        tabs.addView(historyTab, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(tabs)

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        historyList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(results)
            addView(historyList)
        }
        scroll = ScrollView(this).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        styleTabs()

        val updateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        versionText = TextView(this).apply { textSize = 12f }
        val updateButton = Button(this).apply { text = "עדכן yt-dlp" }
        updateButton.setOnClickListener { updateYtDlp(updateButton) }
        updateRow.addView(versionText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        updateRow.addView(updateButton)
        root.addView(updateRow)

        appUpdateButton = Button(this).apply {
            text = "בדוק עדכון לאפליקציה"
            setOnClickListener { checkAppUpdate() }
        }
        root.addView(appUpdateButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        return root
    }

    private fun resultCard(item: LinkResult): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#888888"))
            }
        }
        val lp = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
        card.layoutParams = lp

        fun small(text: String) = TextView(this).apply {
            this.text = text
            textSize = 12f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_LTR
        }

        when (item) {
            is LinkResult.Success -> {
                card.addView(TextView(this).apply {
                    text = item.title
                    setTypeface(typeface, Typeface.BOLD)
                    textSize = 15f
                })
                card.addView(small(item.source))
                item.links.forEach { link ->
                    card.addView(TextView(this).apply {
                        text = link.label
                        setPadding(0, dp(8), 0, 0)
                    })
                    card.addView(TextView(this).apply {
                        text = link.url
                        textSize = 12f
                        maxLines = 3
                        ellipsize = TextUtils.TruncateAt.END
                        textDirection = View.TEXT_DIRECTION_LTR
                        setTextIsSelectable(true)
                    })
                    card.addView(Button(this).apply {
                        text = "העתק"
                        setOnClickListener { copy(link.url, "הקישור") }
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }
            }
            is LinkResult.Failure -> {
                card.addView(small(item.source))
                card.addView(TextView(this).apply {
                    text = "שגיאה: ${item.message}"
                    setTextColor(Color.parseColor("#C62828"))
                    setPadding(0, dp(6), 0, 0)
                })
            }
        }
        return card
    }
}
