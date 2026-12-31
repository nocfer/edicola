package dev.nocfer.edicola.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nocfer.edicola.R
import dev.nocfer.edicola.app
import dev.nocfer.edicola.domain.oneLine
import dev.nocfer.edicola.domain.pictureFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

@Composable
fun SavedScreen(nav: Nav) {
    val app = LocalContext.current.app
    val saved by remember {
        combine(app.store.savedItems, app.store.publications) { items, entries ->
            val names = entries.associate { it.publication.id to it.publication.name }
            items.map { it to (names[it.publicationId] ?: it.publicationId) }
        }.flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(null)
    val padding = screenPadding()
    val items = saved
    if (items == null) {
        Header(stringResource(R.string.saved_title), Modifier.padding(padding))
        return
    }
    val state = rememberLazyListState()
    OnTabAgain(nav) { state.animateScrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize(), state, padding) {
        item("header") { Header(stringResource(R.string.saved_title), Modifier.padding(bottom = 8.dp)) }
        if (items.isEmpty()) {
            item("empty") {
                Notice("${stringResource(R.string.saved_empty)} ${stringResource(R.string.saved_empty_body)}") {
                    Action(stringResource(R.string.saved_to_today), look = Look.PRIMARY) { nav.tab(TodayTab) }
                }
            }
            return@LazyColumn
        }
        item("count") {
            Text(pluralStringResource(R.plurals.saved_count, items.size, items.size), Modifier.padding(bottom = 12.dp), color = palette.muted, style = Type.caption)
        }
        itemsIndexed(items, { _, it -> it.first.id }) { index, (item, publication) ->
            val at = ago(item.savedAt ?: item.publishedAt)
            ItemCard(
                publication, stringResource(R.string.saved_saved_when, at), item.title, oneLine(item.summaryText), pictureFor(item.thumbnailUrl),
                item.read, item.summaryOnly, stringResource(R.string.saved_card_aria, item.title, publication, at), Modifier.animateItem(),
                first = index == 0, last = index == items.lastIndex,
                below = {
                    SmallAction(
                        stringResource(R.string.saved_unsave), stringResource(R.string.saved_unsave_aria, item.title),
                        Modifier.padding(start = 12.dp, bottom = 4.dp),
                    ) {
                        nav.toggleSaved(app.store, item.id, true, item.savedAt ?: item.publishedAt)
                    }
                },
            ) { nav.open(Reader(item.id)) }
        }
    }
}
