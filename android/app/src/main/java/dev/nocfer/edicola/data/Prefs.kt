package dev.nocfer.edicola.data

import android.content.Context
import androidx.core.content.edit
import dev.nocfer.edicola.domain.ACCENT_CHOICES
import dev.nocfer.edicola.domain.Retention
import dev.nocfer.edicola.domain.WHITE
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Theme { SYSTEM, LIGHT, DARK }

enum class ViewMode { LIST, FEED }

/**
 * Everything the reader set, but the Language: that is Android's own setting for the app.
 * [nations] is null until the first run has chosen them.
 */
data class Settings(
    val theme: Theme = Theme.SYSTEM,
    /** RGB, as chosen. */
    val accent: Int = ACCENT_CHOICES.first(),
    val viewMode: ViewMode = ViewMode.FEED,
    val nations: List<String>? = null,
    val retention: Retention = Retention(),
    val lastSyncAt: Long? = null,
)

class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val mutableSettings = MutableStateFlow(read())
    val settings: StateFlow<Settings> = mutableSettings.asStateFlow()

    /** Stores what [change] makes of the settings, with the Retention limits brought into bounds. */
    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val next = change(settings.value).let { it.copy(retention = it.retention.inBounds()) }
        require(next.nations == null || next.nations.isNotEmpty()) { "At least one Nation must stay selected" }
        prefs.edit {
            clear()
            putString("theme", next.theme.name)
            putInt("accent", next.accent)
            putString("viewMode", next.viewMode.name)
            next.nations?.let { putString("nations", it.joinToString(",")) }
            putInt("maxAgeDays", next.retention.maxAgeDays)
            putLong("maxTotalBytes", next.retention.maxTotalBytes)
            putLong("maxImageBytesPerArticle", next.retention.maxImageBytesPerArticle)
            putInt("keepPerPublication", next.retention.keepPerPublication)
            putInt("prefetchPerPublication", next.retention.prefetchPerPublication)
            next.lastSyncAt?.let { putLong("lastSyncAt", it) }
        }
        mutableSettings.value = next
    }

    private fun read(): Settings {
        val usual = Retention()
        return Settings(
            theme = Theme.entries.find { it.name == prefs.getString("theme", null) } ?: Theme.SYSTEM,
            accent = prefs.getInt("accent", ACCENT_CHOICES.first()) and WHITE,
            viewMode = ViewMode.entries.find { it.name == prefs.getString("viewMode", null) } ?: ViewMode.FEED,
            nations = prefs.getString("nations", null)?.split(',')?.filter { it.isNotEmpty() }?.ifEmpty { null },
            retention = Retention(
                prefs.getInt("maxAgeDays", usual.maxAgeDays),
                prefs.getLong("maxTotalBytes", usual.maxTotalBytes),
                prefs.getLong("maxImageBytesPerArticle", usual.maxImageBytesPerArticle),
                prefs.getInt("keepPerPublication", usual.keepPerPublication),
                prefs.getInt("prefetchPerPublication", usual.prefetchPerPublication),
            ).inBounds(),
            lastSyncAt = if ("lastSyncAt" in prefs) prefs.getLong("lastSyncAt", 0) else null,
        )
    }
}
