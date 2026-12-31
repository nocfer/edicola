package dev.nocfer.edicola.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nocfer.edicola.App
import dev.nocfer.edicola.R
import dev.nocfer.edicola.app
import dev.nocfer.edicola.data.FeedFinding
import dev.nocfer.edicola.data.findFeeds
import dev.nocfer.edicola.domain.CatalogEntry
import dev.nocfer.edicola.domain.CategoryGroup
import dev.nocfer.edicola.domain.EdicolaException
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.groupByNation
import dev.nocfer.edicola.domain.guessOrigin
import dev.nocfer.edicola.domain.nationsOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun PublicationsScreen(nav: Nav) {
    val app = LocalContext.current.app
    val entries by app.store.publications.collectAsStateWithLifecycle(null)
    val unread by app.store.unreadCounts.collectAsStateWithLifecycle(emptyMap())
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    val collapsed = rememberSaveable { mutableStateListOf<String>() }
    val padding = screenPadding()
    val header = @Composable {
        Header(stringResource(R.string.pubs_title)) {
            Action(stringResource(R.string.pubs_add_title), look = Look.PRIMARY, icon = Icons.Add, shape = Pill) { adding = true }
        }
    }
    val all = entries
    if (all == null) {
        Box(Modifier.padding(padding)) { header() }
        return
    }
    val nations = remember(all, settings.nations) {
        groupByNation(all.filter { it.publication.country in settings.nations.orEmpty() }, app.catalog.categories)
    }
    val state = rememberLazyListState()
    OnTabAgain(nav) { state.animateScrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize(), state, padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("header") { header() }
        item("intro") {
            val on = all.count { it.publication.enabled }
            Text(
                "${stringResource(R.string.pubs_intro)} ${pluralStringResource(R.plurals.pubs_enabled_count, on, on, all.size)}",
                color = palette.muted, style = Type.caption,
            )
        }
        item("nations") { Nations(nav) }
        for (nation in nations) {
            item(nation.country) {
                Text(
                    nationName(nation.country, app.locale), Modifier.padding(top = 12.dp).semantics { heading() }, palette.text, style = Type.lead,
                )
            }
            items(nation.groups, { "${nation.country}/${it.category}" }) { group ->
                val id = "${nation.country}/${group.category}"
                Category(group, id !in collapsed, unread, nav) { if (!collapsed.remove(id)) collapsed += id }
            }
        }
    }
    if (adding) AddDialog(nav) { adding = false }
}

fun nationName(country: String, locale: Locale): String = Locale.Builder().setRegion(country).build().getDisplayCountry(locale)

/** Which Nations the Catalog shows. At least one. */
@Composable
fun Nations(nav: Nav) {
    val app = LocalContext.current.app
    val entries by app.store.publications.collectAsStateWithLifecycle(emptyList())
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    Section(stringResource(R.string.pubs_nations)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (country in nationsOf(entries)) {
                val on = country in settings.nations.orEmpty()
                Chip(nationName(country, app.locale), on) {
                    nav.save { if (!app.showNation(country, !on)) nav.say(R.string.pubs_need_nation) }
                }
            }
        }
    }
}

private val categoryNames = mapOf(
    "news" to R.string.pubs_category_news, "politics" to R.string.pubs_category_politics, "business" to R.string.pubs_category_business,
    "technology" to R.string.pubs_category_technology, "science" to R.string.pubs_category_science, "culture" to R.string.pubs_category_culture,
    "sport" to R.string.pubs_category_sport, "local" to R.string.pubs_category_local,
)

@Composable
private fun Category(group: CategoryGroup, open: Boolean, unread: Map<String, Int>, nav: Nav, toggle: () -> Unit) = Card(Modifier.animateContentSize()) {
    val category = group.category
    val name = when (category) {
        null -> stringResource(R.string.pubs_category_custom)
        in categoryNames -> stringResource(categoryNames.getValue(category))
        // The Catalog has one this version has no word for.
        else -> category.replaceFirstChar(Char::titlecase)
    }
    val turned by animateFloatAsState(if (open) 0f else -90f, label = "chevron")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = toggle).padding(16.dp, 8.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Label(name, Modifier.weight(1f).semantics { heading() })
        val on = group.publications.count { it.publication.enabled }
        Text(pluralStringResource(R.plurals.pubs_enabled_count, on, on, group.publications.size), color = palette.faint, style = Type.caption)
        Icon(Icons.Down, null, Modifier.size(16.dp).rotate(turned), palette.muted)
    }
    if (open) {
        group.publications.forEachIndexed { index, entry ->
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = palette.hairline)
            PublicationRow(entry, if (entry.publication.enabled) unread[entry.publication.id] ?: 0 else 0, nav)
        }
    }
}

@Composable
private fun PublicationRow(entry: CatalogEntry, unread: Int, nav: Nav) {
    val app = LocalContext.current.app
    val publication = entry.publication
    Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(publication.name, Modifier.weight(1f, false), palette.text, style = Type.strong)
                if (unread > 0) Count(unread, Modifier.labelled(stringResource(R.string.today_unread_count, unread)))
            }
            val notes = listOfNotNull(
                domainOf(publication.siteUrl.ifEmpty { publication.feedUrl }),
                stringResource(R.string.pubs_truncated).takeIf { publication.truncated },
                stringResource(R.string.pubs_not_in_catalog).takeIf { !entry.inCatalog && !publication.custom },
            )
            Text(notes.joinToString(" · "), color = palette.faint, style = Type.caption)
            publication.lastError?.let { Text(stringResource(publicationError(it)), color = palette.link, style = Type.caption) }
            if (unread > 0 || publication.custom) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val markAll = stringResource(R.string.today_mark_all_read)
                    if (unread > 0) SmallAction(markAll, "$markAll · ${publication.name}") { nav.markAllRead(app.store, publication.id, publication.name) }
                    val remove = stringResource(R.string.pubs_remove)
                    if (publication.custom) {
                        SmallAction(remove, "$remove · ${publication.name}") {
                            nav.save {
                                app.store.removeCustomPublication(publication.id)
                                nav.say(R.string.pubs_removed_toast, publication.name)
                            }
                        }
                    }
                }
            }
        }
        Switch(
            publication.enabled,
            { on -> nav.save { if (app.setEnabled(entry, on)) nav.say(R.string.pubs_sync_started, publication.name) } },
            Modifier.labelled(stringResource(R.string.pubs_toggle_aria, publication.name)),
            colors = SwitchDefaults.colors(
                checkedThumbColor = AccentInk, checkedTrackColor = palette.accent, uncheckedThumbColor = palette.muted,
                uncheckedTrackColor = palette.chip, uncheckedBorderColor = palette.hairline,
            ),
        )
    }
}

fun domainOf(url: String): String? = url.toUri().host?.removePrefix("www.")

// ---- Add by URL ----

@Composable
private fun AddDialog(nav: Nav, close: () -> Unit) {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    var address by rememberSaveable { mutableStateOf("") }
    var looking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Failure?>(null) }
    var findings by remember { mutableStateOf<List<FeedFinding>>(emptyList()) }
    var chosen by remember { mutableStateOf<FeedFinding?>(null) }

    fun attempt(work: suspend () -> Unit) = scope.launch {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = (e as? EdicolaException)?.failure ?: Failure.INTERNAL
        }
    }

    fun lookUp() {
        if (looking || address.isBlank()) return
        looking = true
        error = null
        findings = emptyList()
        chosen = null
        attempt {
            try {
                findings = withContext(Dispatchers.IO) { findFeeds(address, app.fetcher) }
                chosen = findings.singleOrNull()
            } finally {
                looking = false
            }
        }
    }

    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Card(Modifier.padding(16.dp).widthIn(max = 420.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
                Label(stringResource(R.string.pubs_add_title), Modifier.semantics { heading() })
                Text(stringResource(R.string.pubs_add_hint), color = palette.muted, style = Type.caption)
                Field(
                    address, { address = it }, stringResource(R.string.pubs_add_placeholder), Modifier.fillMaxWidth(),
                    KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search), ::lookUp,
                )
                Action(
                    stringResource(if (looking) R.string.pubs_add_looking else R.string.pubs_add_find), Modifier.fillMaxWidth(), Look.PRIMARY,
                    enabled = !looking && address.isNotBlank(), onClick = ::lookUp,
                )
                error?.let {
                    Text(
                        stringResource(publicationError(it)), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, palette.link, style = Type.caption,
                    )
                }
                if (findings.isNotEmpty()) Label(stringResource(R.string.pubs_add_found), Modifier.semantics { heading() })
                for (finding in findings) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(finding.title, color = palette.text, style = Type.strong)
                            val notes = listOfNotNull(
                                domainOf(finding.feedUrl), pluralStringResource(R.plurals.pubs_add_items, finding.itemCount, finding.itemCount),
                                stringResource(R.string.pubs_truncated).takeIf { finding.truncated },
                            )
                            Text(notes.joinToString(" · "), color = palette.faint, style = Type.caption)
                        }
                        if (findings.size > 1) Action(stringResource(R.string.pubs_add_use)) { chosen = finding }
                    }
                }
                chosen?.let { finding ->
                    Draft(finding, app, saving, close) { name, country, language ->
                        saving = true
                        attempt {
                            try {
                                val added = app.addPublication(finding, name, country, language)
                                nav.say(R.string.pubs_add_added, added.name)
                                close()
                            } finally {
                                saving = false
                            }
                        }
                    }
                }
            }
        }
    }
}

/** What the Feed says about itself, for the reader to correct. */
@Composable
private fun Draft(finding: FeedFinding, app: App, saving: Boolean, cancel: () -> Unit, add: (String, String, String) -> Unit) {
    val origin = remember(finding) {
        guessOrigin(finding.language, app.prefs.settings.value.nations?.firstOrNull() ?: "GB", app.locale.language)
    }
    var name by rememberSaveable(finding.feedUrl) { mutableStateOf(finding.title) }
    var country by rememberSaveable(finding.feedUrl) { mutableStateOf(origin.country) }
    var language by rememberSaveable(finding.feedUrl) { mutableStateOf(origin.language) }
    Named(R.string.pubs_add_name) { Field(name, { name = it.take(120) }, "", Modifier.fillMaxWidth()) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Named(R.string.pubs_add_nation, Modifier.weight(1f)) { Field(country, { country = it.take(2).uppercase() }, "") }
        Named(R.string.pubs_add_language, Modifier.weight(1f)) { Field(language, { language = it.take(3).lowercase() }, "") }
    }
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End), Arrangement.spacedBy(8.dp)) {
        Action(stringResource(R.string.pubs_add_cancel), onClick = cancel)
        Action(stringResource(R.string.pubs_add_confirm), look = Look.PRIMARY, enabled = !saving) { add(name, country, language) }
    }
}

@Composable
private fun Named(name: Int, modifier: Modifier = Modifier, field: @Composable () -> Unit) =
    // Merged, so the field is read out with its name.
    Column(modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(4.dp)) {
        Text(stringResource(name), color = palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.caption)
        field()
    }

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboard: KeyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
    done: () -> Unit = {},
) = OutlinedTextField(
    value, onChange, modifier, textStyle = Type.body, singleLine = true, shape = ControlShape,
    placeholder = { Text(placeholder, color = palette.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.body) },
    keyboardOptions = keyboard, keyboardActions = KeyboardActions { done() },
    colors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = palette.bg, unfocusedContainerColor = palette.bg, unfocusedBorderColor = palette.hairline,
        focusedBorderColor = palette.accent, cursorColor = palette.accent, focusedTextColor = palette.text, unfocusedTextColor = palette.text,
    ),
)
