package dev.nocfer.edicola.ui

import android.content.Context
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEvent
import dev.nocfer.edicola.App
import dev.nocfer.edicola.R
import dev.nocfer.edicola.app
import dev.nocfer.edicola.data.Store
import dev.nocfer.edicola.domain.EdicolaException
import dev.nocfer.edicola.domain.Failure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object TodayTab : NavKey
@Serializable data object SavedTab : NavKey
@Serializable data object PublicationsTab : NavKey
@Serializable data object SettingsTab : NavKey
@Serializable data class Reader(val itemId: String) : NavKey
@Serializable data class Story(val publicationId: String) : NavKey
@Serializable data object Licences : NavKey

private val tabs = listOf(
    Triple(TodayTab, R.string.nav_today, Icons.Today),
    Triple(SavedTab, R.string.nav_saved, Icons.Bookmark),
    Triple(PublicationsTab, R.string.nav_publications, Icons.Publications),
    Triple(SettingsTab, R.string.nav_settings, Icons.Settings),
)

/** What a screen can do beyond itself. */
class Nav(private val stack: MutableList<NavKey>, private val app: App, private val message: (String, (() -> Unit)?) -> Unit) {
    /** Where the Story player grows from: the middle of the tapped ring, in the window. */
    var ring: Offset? = null

    /** Counts the taps on the tab already open, which ask for its top. */
    var toTop by mutableIntStateOf(0)

    fun open(key: NavKey) {
        // Two quick taps are one.
        if (stack.last() != key) stack.add(key)
    }

    /** Closes [key] if it is still showing: a screen on its way out must not take the next one with it. */
    fun close(key: NavKey) {
        if (stack.size > 1 && stack.last() == key) stack.removeAt(stack.lastIndex)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** Back from a tab goes to Today first, and then out. */
    fun tab(key: NavKey) {
        if (stack.last() == key) {
            toTop++
            return
        }
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        if (key != TodayTab) stack.add(key)
    }

    fun say(text: Int, vararg values: Any) = message(app.getString(text, *values), null)

    fun say(text: String) = message(text, null)

    /** [savedAt] puts an Item back in its place when the reader undoes it. */
    fun toggleSaved(store: Store, itemId: String, saved: Boolean, savedAt: Long = System.currentTimeMillis()) = save {
        store.setSaved(itemId, !saved)
        if (!saved) return@save say(R.string.app_saved_toast)
        message(app.getString(R.string.app_unsaved_toast)) { save { store.setSaved(itemId, true, savedAt) } }
    }

    /** Of one Publication, or of all when there is none. It can be undone, so nothing asks first. */
    fun markAllRead(store: Store, publicationId: String?, name: String?) = save {
        val changed = store.markAllRead(publicationId)
        val text = if (name == null) app.getString(R.string.today_marked_everything_read) else app.getString(R.string.today_marked_all_read, name)
        message(text) { save { store.markUnread(changed) } }
    }

    /** From one Article to the next: back still goes to where the first was opened. */
    fun next(itemId: String) {
        stack[stack.lastIndex] = Reader(itemId)
    }

    /** Whether the Reader was opened from Today, whose order then says what comes next. */
    val fromToday: Boolean get() = stack.getOrNull(stack.lastIndex - 1) == TodayTab

    fun original(context: Context, link: String) {
        if (!context.openLink(link)) say(R.string.error_no_app_for_link)
    }

    /** Runs a change that outlives the screen, and says so when it fails. */
    fun save(change: suspend () -> Unit) {
        app.scope.launch {
            try {
                change()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Edicola", e)
                say((e as? EdicolaException)?.failure?.takeIf { it != Failure.INTERNAL }?.let(::publicationError) ?: R.string.error_failed)
            }
        }
    }
}

private val AnimatedContentTransitionScope<Scene<NavKey>>.betweenTabs
    get() = listOf(initialState, targetState).all { scene -> scene.entries.last().metadata.containsKey("tab") }

@Composable
fun Root() {
    val app = LocalContext.current.app
    val stack = rememberNavBackStack(TodayTab)
    val snackbar = remember { SnackbarHostState() }
    val nav = remember(stack) {
        Nav(stack, app) { text, undo ->
            app.scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val label = undo?.let { app.getString(R.string.app_undo) }
                val result = snackbar.showSnackbar(text, label, duration = if (undo == null) SnackbarDuration.Short else SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) undo?.invoke()
            }
        }
    }
    val online by app.online.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(online) {
        if (!online) return@LaunchedEffect
        brokenPictures.clear()
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { app.syncIfStale() }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(60_000 - now % 60_000)
            }
        }
    }
    val window = LocalWindowInfo.current.containerSize
    val current = stack.last()
    val wide = isWide
    val onTab = tabs.any { it.first == current }

    CompositionLocalProvider(LocalNow provides now) {
        // The window has this colour already: painting it here too would be one more layer under every screen.
        val screen = LocalActivity.current?.window
        val bg = palette.bg
        LaunchedEffect(bg) { screen?.setBackgroundDrawable(bg.toArgb().toDrawable()) }
        Box(Modifier.fillMaxSize()) {
            val fade = tween<Float>(MEDIUM, easing = Ease)
            // Between tabs it only fades. Over a tab a screen comes nearer, and goes back the same way.
            val forward: AnimatedContentTransitionScope<Scene<NavKey>>.() -> ContentTransform = {
                (if (betweenTabs) fadeIn(fade) else fadeIn(fade) + scaleIn(fade, .96f)) togetherWith fadeOut(fade)
            }
            val backward: AnimatedContentTransitionScope<Scene<NavKey>>.() -> ContentTransform = {
                fadeIn(fade) togetherWith (if (betweenTabs) fadeOut(fade) else fadeOut(fade) + scaleOut(fade, .96f))
            }
            fun ring() = nav.ring?.let { TransformOrigin(it.x / window.width, it.y / window.height) } ?: TransformOrigin.Center
            val isTab = mapOf<String, Any>("tab" to true)
            NavDisplay(
                backStack = stack,
                onBack = nav::back,
                transitionSpec = forward,
                popTransitionSpec = backward,
                // The finger can hold this one anywhere, so it never shows two screens through each other.
                predictivePopTransitionSpec = { edge ->
                    EnterTransition.None togetherWith
                        slideOutHorizontally(tween(300, easing = LinearEasing)) { if (edge == NavigationEvent.EDGE_RIGHT) -it else it }
                },
                entryProvider = entryProvider {
                    entry<TodayTab>(metadata = isTab) { UnderClock { TodayScreen(nav) } }
                    entry<SavedTab>(metadata = isTab) { UnderClock { SavedScreen(nav) } }
                    entry<PublicationsTab>(metadata = isTab) { UnderClock { PublicationsScreen(nav) } }
                    entry<SettingsTab>(metadata = isTab) { UnderClock { SettingsScreen(nav) } }
                    entry<Reader> { UnderClock { ReaderScreen(it, nav) } }
                    entry<Story>(
                        metadata = NavDisplay.transitionSpec {
                            // Today stays behind until the player covers it.
                            fadeIn(tween(FAST)) + scaleIn(tween(SLOW, easing = Ease), .1f, ring()) togetherWith
                                ExitTransition.KeepUntilTransitionsFinished
                        } + NavDisplay.popTransitionSpec {
                            fadeIn(tween(FAST)) togetherWith
                                scaleOut(tween(ARRIVE, easing = Ease), .1f, ring()) + fadeOut(tween(MEDIUM, 80))
                        } + NavDisplay.predictivePopTransitionSpec {
                            EnterTransition.None togetherWith
                                scaleOut(tween(ARRIVE, easing = LinearEasing), .1f, ring()) + fadeOut(tween(80, 200))
                        },
                    ) { StoryScreen(it, nav) }
                    entry<Licences> { UnderClock { LicencesScreen(nav) } }
                },
            )
            AnimatedVisibility(
                onTab, Modifier.align(if (wide) Alignment.CenterStart else Alignment.BottomCenter),
                enter = if (wide) fadeIn(fade) else fadeIn(fade) + slideInVertically { it / 2 },
                exit = if (wide) fadeOut(fade) else fadeOut(fade) + slideOutVertically { it / 2 },
            ) {
                Box {
                    Bar(Modifier.selectableGroup()) {
                        for ((key, label, icon) in tabs) {
                            val selected = key == current
                            BarItem(
                                icon, stringResource(label), selected,
                                Modifier.selectable(selected, role = Role.Tab) { nav.tab(key) },
                            )
                        }
                    }
                }
            }
            SnackbarHost(
                snackbar,
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (wide) 16.dp else 80.dp).widthIn(max = 520.dp),
            ) {
                Snackbar(it, shape = ControlShape, containerColor = palette.text, contentColor = palette.bg)
            }
        }
    }
}

/**
 * Text that scrolls under the clock is not readable, and makes the clock unreadable too. Each screen
 * brings its own cover, opaque as it is, and so moves in a transition as one piece.
 */
@Composable
private fun UnderClock(screen: @Composable () -> Unit) = Box(Modifier.fillMaxSize().background(palette.bg)) {
    screen()
    Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing).background(palette.bg))
}
