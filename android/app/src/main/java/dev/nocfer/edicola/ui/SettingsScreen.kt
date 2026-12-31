package dev.nocfer.edicola.ui

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.storage.StorageManager
import android.text.format.Formatter
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nocfer.edicola.R
import dev.nocfer.edicola.app
import dev.nocfer.edicola.data.SCHEMA_VERSION
import dev.nocfer.edicola.data.Theme
import dev.nocfer.edicola.domain.Language
import dev.nocfer.edicola.domain.MIB
import dev.nocfer.edicola.domain.Retention
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun SettingsScreen(nav: Nav) {
    val app = LocalContext.current.app
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    OnTabAgain(nav) { scroll.animateScrollTo(0) }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(screenPadding()), Arrangement.spacedBy(12.dp)) {
        Header(stringResource(R.string.settings_title))
        Section(stringResource(R.string.settings_appearance)) {
            val names = mapOf(
                Theme.SYSTEM to R.string.settings_theme_system, Theme.LIGHT to R.string.settings_theme_light, Theme.DARK to R.string.settings_theme_dark,
            )
            Choice(R.string.settings_theme) {
                for ((theme, name) in names) Chip(stringResource(name), theme == settings.theme, role = Role.RadioButton) { app.setTheme(theme) }
            }
        }
        Section(stringResource(R.string.settings_language)) {
            Choice(R.string.settings_language) {
                for (language in Language.entries) {
                    val own = Locale.forLanguageTag(language.tag)
                    // Each in its own words, for a reader who does not know the other.
                    Chip(own.getDisplayLanguage(own).replaceFirstChar(Char::titlecase), app.locale == own, role = Role.RadioButton) {
                        app.setLanguage(language)
                    }
                }
            }
        }
        Nations(nav)
        SyncCard(settings.lastSyncAt, nav)
        RetentionCard(settings.retention, nav)
        StorageCard(nav)
        Section(stringResource(R.string.settings_about)) {
            val version = remember { app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty() }
            Fact(stringResource(R.string.settings_about_version), version, mono = true)
            Fact(stringResource(R.string.settings_about_schema), "$SCHEMA_VERSION", mono = true)
            Action(stringResource(R.string.settings_licences)) { nav.open(Licences) }
        }
    }
}

@Composable
private fun Choice(name: Int, options: @Composable RowScope.() -> Unit) = FlowRow(
    Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
) {
    Text(stringResource(name), Modifier.padding(end = 12.dp), palette.text, style = Type.body)
    Row(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp), content = options)
}

/** A name and its value, on two lines when they do not fit on one. */
@Composable
private fun Fact(name: String, value: String, mono: Boolean = false) = FlowRow(
    Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.SpaceBetween,
) {
    Text(name, Modifier.padding(end = 12.dp), palette.text, style = Type.body)
    Text(value, color = palette.muted, style = if (mono) Type.body.copy(fontFamily = FontFamily.Monospace) else Type.body)
}

@Composable
private fun SyncCard(lastSyncAt: Long?, nav: Nav) = Section(stringResource(R.string.sync_title)) {
    val app = LocalContext.current.app
    val sync by app.syncer.state.collectAsStateWithLifecycle()
    val entries by app.store.publications.collectAsStateWithLifecycle(null)
    val all = entries ?: return@Section
    if (all.none { it.publication.enabled }) {
        Text(stringResource(R.string.settings_sync_no_publications), color = palette.muted, style = Type.body)
        Action(stringResource(R.string.settings_sync_choose), look = Look.PRIMARY) { nav.tab(PublicationsTab) }
        return@Section
    }
    Fact(stringResource(R.string.sync_last_synced), if (lastSyncAt == null) stringResource(R.string.sync_never) else ago(lastSyncAt))
    Action(stringResource(if (sync.running) R.string.sync_running else R.string.sync_now), look = Look.PRIMARY, enabled = !sync.running) {
        if (!app.syncNow()) nav.say(R.string.pubs_error_offline)
    }
    val summary = sync.lastSummary
    val line = syncLine(sync)
        ?: summary?.let { stringResource(R.string.sync_summary, it.itemsStored, it.articlesOk, it.imagesStored) }
    if (line != null) Text(line, color = palette.muted, style = Type.caption)
    if (!sync.running && summary != null && summary.feedsFailed > 0) {
        Text(pluralStringResource(R.plurals.sync_failed, summary.feedsFailed, summary.feedsFailed), color = palette.link, style = Type.caption)
    }
}

/** One number of Retention, in the unit the reader sees. */
private class Limit(val name: Int, val unit: Int, val get: (Retention) -> Long, val set: Retention.(Long) -> Retention)

private val limits = listOf(
    Limit(R.string.settings_retention_max_age_days, R.string.settings_retention_unit_days, { it.maxAgeDays.toLong() }) { copy(maxAgeDays = it.toInt()) },
    Limit(R.string.settings_retention_max_total_bytes, R.string.settings_retention_unit_bytes, { it.maxTotalBytes / MIB }) { copy(maxTotalBytes = it * MIB) },
    Limit(R.string.settings_retention_max_image_bytes_per_article, R.string.settings_retention_unit_bytes, { it.maxImageBytesPerArticle / MIB }) { copy(maxImageBytesPerArticle = it * MIB) },
    Limit(R.string.settings_retention_keep_per_publication, R.string.settings_retention_unit_items, { it.keepPerPublication.toLong() }) { copy(keepPerPublication = it.toInt()) },
    Limit(R.string.settings_retention_prefetch_per_publication, R.string.settings_retention_unit_items, { it.prefetchPerPublication.toLong() }) { copy(prefetchPerPublication = it.toInt()) },
)

/** What was typed, as limits that are allowed. An empty field keeps the limit it had. */
fun retentionFrom(typed: List<String>, stored: Retention): Retention =
    limits.zip(typed).fold(stored) { all, (limit, text) -> text.toLongOrNull()?.let { limit.set(all, it) } ?: all }.inBounds()

fun textsOf(retention: Retention): List<String> = limits.map { "${it.get(retention)}" }

@Composable
private fun RetentionCard(stored: Retention, nav: Nav) = Section(stringResource(R.string.settings_retention)) {
    val app = LocalContext.current.app
    val resources = LocalResources.current
    var typed by rememberSaveable(stored) { mutableStateOf(textsOf(stored)) }
    val usual = Retention()
    Text(stringResource(R.string.settings_retention_about), color = palette.muted, style = Type.caption)
    limits.forEachIndexed { index, limit ->
        FlowRow(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.padding(end = 12.dp)) {
                Text(stringResource(limit.name), color = palette.text, style = Type.body)
                Text(stringResource(R.string.settings_retention_default, limit.get(usual)), color = palette.faint, style = Type.caption)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Field(
                    // Four digits are the most a limit has, and no more than that can overflow.
                    typed[index], { text -> typed = typed.toMutableList().also { it[index] = text.filter(Char::isDigit).take(4) } }, "", Modifier.width(88.dp),
                    KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                )
                Text(stringResource(limit.unit), Modifier.widthIn(min = 40.dp), palette.muted, softWrap = false, style = Type.caption)
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val next = retentionFrom(typed, stored)
        Action(stringResource(R.string.settings_retention_save), look = Look.PRIMARY, enabled = next != stored) {
            nav.save {
                val evicted = app.setRetention(next)
                nav.say(
                    if (evicted == 0) resources.getString(R.string.settings_retention_saved)
                    else resources.getQuantityString(R.plurals.settings_retention_evicted, evicted, evicted),
                )
            }
        }
        Action(stringResource(R.string.settings_retention_reset)) { typed = textsOf(usual) }
    }
}

private class Disk(val used: Long?, val free: Long)

private fun diskOf(context: Context): Disk {
    val used = try {
        val stats = context.getSystemService(StorageStatsManager::class.java).queryStatsForUid(StorageManager.UUID_DEFAULT, Process.myUid())
        stats.dataBytes
    } catch (e: Exception) {
        Log.w("Edicola", "Storage could not be measured", e)
        null
    }
    return Disk(used, context.filesDir.usableSpace)
}

@Composable
private fun StorageCard(nav: Nav) = Section(stringResource(R.string.settings_storage)) {
    val context = LocalContext.current
    val app = context.app
    val usage by app.store.usage.collectAsStateWithLifecycle(null)
    val disk by produceState<Disk?>(null, usage) { value = withContext(Dispatchers.IO) { diskOf(app) } }
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)

    Text(stringResource(R.string.settings_storage_about), color = palette.muted, style = Type.caption)
    disk?.let { disk ->
        disk.used?.let { Fact(stringResource(R.string.settings_storage_used), size(it)) }
        Fact(stringResource(R.string.settings_storage_free), size(disk.free))
    }
    usage?.let {
        Fact(stringResource(R.string.settings_storage_table_items), "${it.items}")
        Fact(stringResource(R.string.settings_storage_saved_items), "${it.savedItems}")
        Fact(stringResource(R.string.settings_storage_table_articles), "${it.articles} · ${size(it.articleBytes)}")
        Fact(stringResource(R.string.settings_storage_table_images), "${it.images} · ${size(it.imageBytes)}")
    }
    HorizontalDivider(color = palette.hairline)
    Danger(R.string.settings_storage_clear, R.string.settings_storage_clear_hint, R.string.settings_storage_clear_confirm) {
        nav.save {
            app.clearContent()
            nav.say(R.string.settings_storage_clear_done)
        }
    }
    Danger(R.string.settings_storage_reset, R.string.settings_storage_reset_hint, R.string.settings_storage_reset_confirm) {
        nav.save {
            app.reset()
            nav.tab(TodayTab)
        }
    }
}

/** What cannot be undone asks first. */
@Composable
private fun Danger(name: Int, hint: Int, question: Int, action: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    Text(stringResource(hint), color = palette.muted, style = Type.caption)
    Action(stringResource(name), look = Look.DANGER) { asking = true }
    if (asking) {
        AlertDialog(
            { asking = false }, shape = CardShape, containerColor = palette.card, textContentColor = palette.text,
            confirmButton = {
                Action(stringResource(name), look = Look.DANGER) {
                    asking = false
                    action()
                }
            },
            dismissButton = { Action(stringResource(R.string.pubs_add_cancel)) { asking = false } },
            text = { Text(stringResource(question), style = Type.body) },
        )
    }
}

// ---- Licences ----

private val libraries = listOf(
    "Readability" to null, "Android Jetpack" to "The Android Open Source Project", "Kotlin, coroutines, serialization" to "JetBrains s.r.o.",
    "OkHttp, Okio" to "Square, Inc.", "Coil" to "Coil Contributors", "jsoup (MIT)" to "Jonathan Hedley",
)

@Composable
fun LicencesScreen(nav: Nav) {
    val resources = LocalResources.current
    val texts by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            listOf(R.raw.jsoup_mit, R.raw.apache_2_0).map { id -> resources.openRawResource(id).bufferedReader().use { it.readText().trim() } }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(screenPadding()), Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.Back, stringResource(R.string.reader_back), onClick = nav::back)
            Header(stringResource(R.string.settings_licences))
        }
        Text(stringResource(R.string.settings_licences_about), color = palette.muted, style = Type.body)
        Section(stringResource(R.string.settings_licences)) {
            for ((name, owner) in libraries) {
                Column {
                    Text(name, color = palette.text, style = Type.strong)
                    Text(owner ?: stringResource(R.string.settings_licences_readability), color = palette.muted, style = Type.caption)
                }
            }
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (text in texts) Card { Text(text, Modifier.padding(16.dp), palette.muted, style = Type.caption, textAlign = TextAlign.Start) }
            }
        }
    }
}
