package dev.nocfer.edicola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
import dev.nocfer.edicola.domain.EdicolaException
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.groupByNation
import dev.nocfer.edicola.domain.guessOrigin
import dev.nocfer.edicola.domain.identityOf
import dev.nocfer.edicola.domain.nationsOf
import dev.nocfer.edicola.domain.plain
import dev.nocfer.edicola.domain.search
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PublicationsScreen(nav: Nav) {
    val app = LocalContext.current.app
    val entries by app.store.publications.collectAsStateWithLifecycle(null)
    val unread by app.store.unreadCounts.collectAsStateWithLifecycle(emptyMap())
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    var typed by rememberSaveable { mutableStateOf("") }
    // Null until there is something to choose by.
    var finding by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    val padding = screenPadding()
    val header = @Composable {
        Header(stringResource(R.string.pubs_title)) {
            Action(stringResource(R.string.pubs_add_open), icon = Icons.Add, shape = Pill) { adding = "" }
        }
    }
    val all = entries
    if (all == null) {
        Box(Modifier.padding(padding)) { header() }
        return
    }
    // One switched off by mistake stays where it was, until the reader looks elsewhere.
    val stay = remember(finding) { mutableStateListOf<String>() }
    val own = all.filter { (it) -> it.enabled || it.custom }.map { it.publication.id }
    LaunchedEffect(own, finding) {
        stay += own - stay.toSet()
        if (finding == null) finding = own.isEmpty()
    }
    val state = rememberLazyListState()
    OnTabAgain(nav) { state.animateScrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize().imePadding(), state, padding) {
        fun rows(of: List<CatalogEntry>) = itemsIndexed(of, { _, it -> it.publication.id }) { index, entry ->
            PublicationRow(entry, unread[entry.publication.id] ?: 0, index == 0, index == of.lastIndex, nav)
        }
        fun note(text: Int) = item("note") { Text(stringResource(text), Modifier.padding(vertical = 8.dp), palette.muted, style = Type.body) }
        item("header") { header() }
        item("search") {
            Field(
                typed, { typed = it }, stringResource(R.string.pubs_search), Modifier.fillMaxWidth().padding(vertical = 12.dp),
                KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), leading = Icons.Search,
            ) { typed = "" }
        }
        if (typed.isNotBlank()) {
            val found = search(all, typed)
            rows(found)
            if (found.isEmpty()) note(R.string.pubs_search_nothing)
            item("add") {
                Action(stringResource(R.string.pubs_search_add), Modifier.padding(top = 12.dp), if (found.isEmpty()) Look.PRIMARY else Look.PLAIN, icon = Icons.Add) {
                    adding = typed.trim().takeIf { '.' in it }.orEmpty()
                }
            }
            return@LazyColumn
        }
        item("switch") {
            TwoSides(finding == true, "${stringResource(R.string.pubs_yours)} · ${own.size}", stringResource(R.string.pubs_find)) { finding = it }
        }
        if (finding != true) {
            val yours = all.filter { it.publication.id in stay || it.publication.id in own }.sortedBy { plain(it.publication.name) }
            item("space") { Spacer(Modifier.height(16.dp)) }
            rows(yours)
            if (yours.isEmpty()) note(R.string.settings_sync_no_publications)
            return@LazyColumn
        }
        val nations = nationsOf(all)
        if (nations.size > 1) item("nations") {
            Box(Modifier.padding(top = 16.dp)) {
                SideRow(padding) {
                    for (country in nations) {
                        val on = country in settings.nations.orEmpty()
                        Chip(nationName(country, app.locale), on) {
                            nav.save { if (!app.showNation(country, !on)) nav.say(R.string.pubs_need_nation) }
                        }
                    }
                }
            }
        }
        val shown = groupByNation(all.filter { it.inCatalog && it.publication.country in settings.nations.orEmpty() }, app.catalog.categories)
        val categories = app.catalog.categories.filter { name -> shown.any { nation -> nation.groups.any { it.category == name } } }
        // A Category the Nations on screen do not have would show nothing.
        val chosen = category.takeIf { it in categories }
        item("categories") {
            Box(Modifier.padding(top = 8.dp)) {
                SideRow(padding) {
                    Chip(stringResource(R.string.today_all), chosen == null, role = Role.RadioButton) { category = null }
                    for (name in categories) Chip(categoryName(name), chosen == name, role = Role.RadioButton) { category = name }
                }
            }
        }
        for (nation in shown) for (group in nation.groups) {
            if (chosen != null && group.category != chosen) continue
            item("${nation.country}/${group.category}") {
                val where = nationName(nation.country, app.locale).takeIf { shown.size > 1 }
                val title = listOfNotNull(group.category?.let { categoryName(it) }, where).joinToString(" · ")
                Label(title, Modifier.padding(start = 4.dp, top = 24.dp, bottom = 8.dp).semantics { heading() })
            }
            rows(group.publications)
        }
    }
    adding?.let { address ->
        AddDialog(nav, address, { adding = null }) {
            adding = null
            typed = ""
            finding = false
        }
    }
}

/** Two halves of one screen, and which one is shown: Material's connected buttons. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TwoSides(second: Boolean, first: String, other: String, choose: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        for ((side, name) in listOf(false to first, true to other)) {
            val on = side == second
            ToggleButton(
                on, { choose(side) }, Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.RadioButton },
                shapes = if (side) ButtonGroupDefaults.connectedTrailingButtonShapes() else ButtonGroupDefaults.connectedLeadingButtonShapes(),
                colors = ToggleButtonDefaults.colors(palette.chip, palette.text, checkedContainerColor = palette.accent, checkedContentColor = AccentInk),
            ) {
                if (on) Icon(Icons.Check, null, Modifier.padding(end = 8.dp).size(18.dp))
                Text(name, textAlign = TextAlign.Center, style = Type.strong)
            }
        }
    }

private fun nationName(country: String, locale: Locale): String = Locale.Builder().setRegion(country).build().getDisplayCountry(locale)

private val categoryNames = mapOf(
    "news" to R.string.pubs_category_news, "politics" to R.string.pubs_category_politics, "business" to R.string.pubs_category_business,
    "technology" to R.string.pubs_category_technology, "science" to R.string.pubs_category_science, "culture" to R.string.pubs_category_culture,
    "sport" to R.string.pubs_category_sport, "local" to R.string.pubs_category_local,
)

/** The Catalog may have one this version has no word for. */
@Composable
private fun categoryName(category: String): String =
    categoryNames[category]?.let { stringResource(it) } ?: category.replaceFirstChar(Char::titlecase)

@Composable
private fun PublicationRow(entry: CatalogEntry, unread: Int, first: Boolean, last: Boolean, nav: Nav) = Column(
    Modifier.fillMaxWidth().clip(sheet(first, last)).background(palette.card),
) {
    if (!first) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = palette.hairline)
    val app = LocalContext.current.app
    val publication = entry.publication
    val switch = { on: Boolean -> nav.save { app.setEnabled(entry, on) } }
    // The whole row switches it. TalkBack has the switch itself, and needs it once.
    Row(
        Modifier.fillMaxWidth().pointerInput(publication.enabled) { detectTapGestures { switch(!publication.enabled) } }.padding(16.dp, 12.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        // Its logo only once it is on: a site the reader did not choose is not asked for anything (ADR-0009).
        val identity = remember(publication) { identityOf(publication).let { if (publication.enabled) it else it.copy(logoUrls = emptyList()) } }
        Disc(identity, 40.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(publication.name, color = palette.text, style = Type.strong)
            val notes = listOfNotNull(
                domainOf(publication.siteUrl.ifEmpty { publication.feedUrl }),
                stringResource(R.string.today_unread_count, unread).takeIf { unread > 0 && publication.enabled },
                stringResource(R.string.pubs_category_custom).takeIf { publication.custom },
                stringResource(R.string.pubs_not_in_catalog).takeIf { !entry.inCatalog && !publication.custom },
            )
            Text(notes.joinToString(" · "), color = palette.faint, style = Type.caption)
            publication.lastError?.let { Text(stringResource(publicationError(it)), color = palette.danger, style = Type.caption) }
            if (publication.custom) {
                val remove = stringResource(R.string.pubs_remove)
                SmallAction(remove, "$remove · ${publication.name}") {
                    nav.save {
                        app.store.removeCustomPublication(publication.id)
                        nav.say(R.string.pubs_removed_toast, publication.name)
                    }
                }
            }
        }
        Switch(
            publication.enabled,
            switch,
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
private fun AddDialog(nav: Nav, start: String, close: () -> Unit, done: () -> Unit) {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    var address by rememberSaveable { mutableStateOf(start) }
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

    // The address was typed in the search already.
    LaunchedEffect(Unit) { lookUp() }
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
                        stringResource(publicationError(it)), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, palette.danger, style = Type.caption,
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
                                done()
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
    leading: ImageVector? = null,
    clear: (() -> Unit)? = null,
) = OutlinedTextField(
    value, onChange, modifier, textStyle = Type.body, singleLine = true, shape = ControlShape,
    placeholder = { Text(placeholder, color = palette.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.body) },
    leadingIcon = leading?.let { { Icon(it, null, Modifier.size(20.dp), palette.muted) } },
    trailingIcon = clear?.takeIf { value.isNotEmpty() }?.let { { IconAction(Icons.Close, stringResource(R.string.pubs_search_clear), tint = palette.muted, onClick = it) } },
    keyboardOptions = keyboard, keyboardActions = KeyboardActions { done() },
    colors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = palette.bg, unfocusedContainerColor = palette.bg, unfocusedBorderColor = palette.hairline,
        focusedBorderColor = palette.accent, cursorColor = palette.accent, focusedTextColor = palette.text, unfocusedTextColor = palette.text,
    ),
)
