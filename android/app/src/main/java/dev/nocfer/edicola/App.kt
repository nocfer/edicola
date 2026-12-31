package dev.nocfer.edicola

import android.app.Application
import android.app.LocaleManager
import android.app.UiModeManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.LocaleList
import androidx.room.Room
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import dev.nocfer.edicola.data.EdicolaDatabase
import dev.nocfer.edicola.data.FeedFinding
import dev.nocfer.edicola.data.Fetcher
import dev.nocfer.edicola.data.Item
import dev.nocfer.edicola.data.Prefs
import dev.nocfer.edicola.data.Publication
import dev.nocfer.edicola.data.STALE_MS
import dev.nocfer.edicola.data.Settings
import dev.nocfer.edicola.data.Store
import dev.nocfer.edicola.data.SyncSummary
import dev.nocfer.edicola.data.Syncer
import dev.nocfer.edicola.data.Theme
import dev.nocfer.edicola.data.fetchArticleNow
import dev.nocfer.edicola.data.runSync
import dev.nocfer.edicola.domain.Catalog
import dev.nocfer.edicola.domain.CatalogEntry
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.Language
import dev.nocfer.edicola.domain.Retention
import dev.nocfer.edicola.domain.TodayModel
import dev.nocfer.edicola.domain.buildTodayModel
import dev.nocfer.edicola.domain.guessOrigin
import dev.nocfer.edicola.domain.inferNations
import dev.nocfer.edicola.domain.nationsOf
import dev.nocfer.edicola.domain.parseCatalog
import dev.nocfer.edicola.ui.pictureLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Collator
import java.util.Locale
import java.util.concurrent.TimeUnit

/** A Sync writes many times a second, and Today reads all its Items each time: this often is enough. */
private const val TODAY_EVERY_MS = 250L

/** What Today shows, and the Enabled Publications it is made of. */
class Today(val model: TodayModel, val publications: List<Publication>)

/** An Article the reader asked for: on its way, or how that ended. */
data class ArticleRequest(val running: Boolean, val failure: Failure? = null)

class App : Application(), SingletonImageLoader.Factory {
    /** Outlives every screen, so a write started by one that closes still lands. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val prefs by lazy { Prefs(this) }
    val catalog: Catalog by lazy { parseCatalog(assets.open("catalog.json").bufferedReader().use { it.readText() }) }
    val store by lazy {
        val database = Room.databaseBuilder(this, EdicolaDatabase::class.java, "edicola.db").build()
        Store(database, File(filesDir, "images"), catalog)
    }
    val fetcher by lazy { Fetcher(isOnline = { online.value }) }

    /** Whether there is a connection, as far as the system knows. */
    val online: StateFlow<Boolean> by lazy {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        fun NetworkCapabilities?.internet() = this?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val online = MutableStateFlow(connectivity.getNetworkCapabilities(connectivity.activeNetwork).internet())
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                online.value = capabilities.internet()
            }

            override fun onLost(network: Network) {
                online.value = false
            }
        })
        online.asStateFlow()
    }

    /** `syncer.state` has the progress and the last summary. */
    val syncer by lazy {
        Syncer(scope) { only, onProgress ->
            runSync(store, fetcher, prefs.settings.value.retention, only, onProgress = onProgress).also { summary ->
                // A Sync that reached nobody must not keep the next one from trying.
                if (summary.feedsOk > 0) prefs.update { it.copy(lastSyncAt = System.currentTimeMillis()) }
            }
        }
    }

    /** The Publication Today is narrowed to, or null for all of them. */
    val todayFilter = MutableStateFlow<String?>(null)

    /** Null until the first read is done. */
    val today: StateFlow<Today?> by lazy {
        val everyMinute = flow {
            while (true) {
                emit(Unit)
                delay(60_000)
            }
        }
        val items = store.items.conflate().transform {
            emit(it)
            delay(TODAY_EVERY_MS)
        }
        combine(items, store.publications, prefs.settings, todayFilter, everyMinute) { all, entries, settings, filter, _ ->
            val byName = compareBy<Publication, String>(Collator.getInstance(locale)) { it.name }
            val enabled = entries.map { it.publication }.filter { it.enabled }.sortedWith(byName)
            // One no longer Enabled has no chip and no ring, so nothing would show that it is a filter.
            val known = filter?.takeIf { id -> enabled.any { it.id == id } }
            Today(buildTodayModel(all, enabled, known, settings.retention), enabled)
        }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)
    }

    /** The Language in use, for what is not a string: dates, sizes and the names of Nations. */
    val locale: Locale get() = Locale.forLanguageTag(getString(R.string.locale))

    override fun onCreate() {
        super.onCreate()
        chooseFirstNations()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = pictureLoader(this)

    private fun chooseFirstNations() {
        if (prefs.settings.value.nations != null) return
        // The device's own locales: the ones of the app start with the Language chosen in it.
        val locales = getSystemService(LocaleManager::class.java).systemLocales.toLanguageTags().split(',')
        prefs.update { it.copy(nations = inferNations(locales, catalog.publications.map { it.country }.distinct())) }
    }

    /** Null goes back to the Language of the device. The screens start again in the new one. */
    fun setLanguage(language: Language?) {
        val locales = if (language == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(language.tag)
        getSystemService(LocaleManager::class.java).applicationLocales = locales
    }

    /** Android applies it, so the splash and the system's own windows follow it too. */
    fun setTheme(theme: Theme) {
        prefs.update { it.copy(theme = theme) }
        getSystemService(UiModeManager::class.java).setApplicationNightMode(
            when (theme) {
                Theme.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                Theme.LIGHT -> UiModeManager.MODE_NIGHT_NO
                Theme.DARK -> UiModeManager.MODE_NIGHT_YES
            },
        )
    }

    /** For the Activity, when the reader opens the app. The background Sync then goes on without it. */
    fun keepSyncing() {
        val everyTwelveHours = PeriodicWorkRequestBuilder<SyncWorker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build()
        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP, everyTwelveHours)
    }

    /** Null when the last Sync is recent enough. */
    fun syncIfStale(): Deferred<SyncSummary>? {
        val age = System.currentTimeMillis() - (prefs.settings.value.lastSyncAt ?: 0)
        // Below zero the clock was set back, and the stamp says nothing.
        return if (age in 0 until STALE_MS) null else syncer.sync()
    }

    /** Switches a Publication, and fetches it at once when it is on. True when a Sync started. */
    suspend fun setEnabled(entry: CatalogEntry, enabled: Boolean): Boolean {
        store.setEnabled(entry, enabled)
        return enabled && syncNow(entry.publication.id)
    }

    /** Offline a Sync can only write a failure on every Publication, so it does not start. */
    fun syncNow(publicationId: String? = null): Boolean {
        if (online.value) syncer.sync(publicationId?.let(::setOf))
        return online.value
    }

    /** Adds the Feed, shows its Nation in the Catalog, and fetches it. */
    suspend fun addPublication(finding: FeedFinding, name: String, country: String, language: String): Publication {
        // Through the same guess as the form started from, so a slip of the finger is not stored.
        val origin = guessOrigin("$language-$country", prefs.settings.value.nations?.firstOrNull() ?: "GB", locale.language)
        val publication = store.addCustomPublication(
            finding.feedUrl, name, origin.country, origin.language, finding.siteUrl, finding.truncated,
        )
        showNation(publication.country, true)
        syncNow(publication.id)
        return publication
    }

    /** False when it is the last Nation, which cannot go. */
    suspend fun showNation(country: String, shown: Boolean): Boolean {
        val all = nationsOf(store.publications.first())
        val now = prefs.settings.value.nations.orEmpty()
        val next = all.filter { if (it == country) shown else it in now }
        if (next.isEmpty()) return false
        prefs.update { it.copy(nations = next) }
        return true
    }

    /** By Item id, since the app started: each one is tried by itself once, and then when the reader says so. */
    val requests = MutableStateFlow<Map<String, ArticleRequest>>(emptyMap())

    fun requestArticle(item: Item) {
        if (requests.value[item.id]?.running == true) return
        requests.update { it + (item.id to ArticleRequest(running = true)) }
        scope.launch {
            val failure = fetchArticleNow(item, store, fetcher, prefs.settings.value.retention)
            requests.update { it + (item.id to ArticleRequest(running = false, failure)) }
        }
    }

    /** Returns how many Items the new limits Evicted. */
    suspend fun setRetention(retention: Retention): Int {
        val before = prefs.settings.value.retention
        prefs.update { it.copy(retention = retention) }
        val after = prefs.settings.value.retention
        if (after.shrinksTo(before)) store.forgetFeedVersions()
        return if (before.shrinksTo(after)) syncer.alone { store.evict(after) } else 0
    }

    /** Deletes all content, and keeps the Publications and the settings. */
    suspend fun clearContent() = syncer.alone(cancel = true) {
        store.clearContent()
        forgetWhatWasFetched()
        prefs.update { it.copy(lastSyncAt = null) }
    }

    /** Puts the app back as it was on the first day. */
    suspend fun reset() = syncer.alone(cancel = true) {
        store.reset()
        forgetWhatWasFetched()
        prefs.update { Settings() }
        chooseFirstNations()
        setTheme(Theme.SYSTEM)
        setLanguage(null)
    }

    private suspend fun forgetWhatWasFetched() = withContext(Dispatchers.IO) {
        requests.value = emptyMap()
        SingletonImageLoader.get(this@App).run {
            memoryCache?.clear()
            diskCache?.clear()
        }
    }
}

val Context.app get() = applicationContext as App

class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        applicationContext.app.syncIfStale()?.await()
        return Result.success()
    }
}
