package dev.nocfer.edicola

import android.app.LocaleManager
import android.os.Looper
import androidx.work.Configuration
import androidx.work.WorkManager
import dev.nocfer.edicola.data.STALE_MS
import dev.nocfer.edicola.data.Theme
import dev.nocfer.edicola.data.ViewMode
import dev.nocfer.edicola.domain.Language
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

/** The real App and Activity, with nothing Enabled, so nothing is fetched. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "it-rIT")
class AppTest {
    private val app = RuntimeEnvironment.getApplication() as App

    @Test fun theFirstStart() = runBlocking {
        val settings = app.prefs.settings.value
        assertEquals(listOf("IT"), settings.nations)
        assertEquals("Oggi" to Locale.ITALY, app.getString(R.string.nav_today) to app.locale)
        assertEquals(ViewMode.FEED, settings.viewMode)
        assertEquals(app.catalog.publications.size, app.store.publications.first().size)
        // On a device its own provider does this before the App starts. Robolectric runs no such providers.
        WorkManager.initialize(app, Configuration.Builder().build())
        Robolectric.buildActivity(MainActivity::class.java).setup()
        val background = WorkManager.getInstance(app).getWorkInfosForUniqueWork("sync").get()
        assertEquals(1, background.size)
        val sync = app.syncer.sync()
        // This is the main thread, which the Sync comes back to.
        while (!sync.isCompleted) shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(app.syncer.state.value.lastSummary)
        assertNull("nothing was synced, so no time is claimed", app.prefs.settings.value.lastSyncAt)
    }

    @Test fun syncOnOpenWaitsForStaleContent() {
        app.prefs.update { it.copy(lastSyncAt = System.currentTimeMillis()) }
        assertNull(app.syncIfStale())
        app.prefs.update { it.copy(lastSyncAt = System.currentTimeMillis() - STALE_MS) }
        assertNotNull(app.syncIfStale())
    }

    @Test fun resetGoesBackToTheFirstDay() = runBlocking {
        val first = app.prefs.settings.value
        val languages = app.getSystemService(LocaleManager::class.java)
        app.setLanguage(Language.ENGLISH)
        assertEquals("en-GB", languages.applicationLocales.toLanguageTags())
        app.setTheme(Theme.DARK)
        app.prefs.update { it.copy(viewMode = ViewMode.LIST, lastSyncAt = 1) }
        app.store.addCustomPublication("https://blog.test/feed", "", "IT", "it", null, true)
        app.reset()
        assertEquals(first, app.prefs.settings.value)
        assertTrue(languages.applicationLocales.isEmpty)
        assertTrue(app.store.publications.first().none { it.publication.custom })
    }
}
