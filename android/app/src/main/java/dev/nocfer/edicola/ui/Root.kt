package dev.nocfer.edicola.ui

import android.content.Context
import android.util.Log
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import dev.nocfer.edicola.App
import dev.nocfer.edicola.R
import dev.nocfer.edicola.app
import dev.nocfer.edicola.data.Store
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.EdicolaException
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
class Nav(private val stack: MutableList<NavKey>, private val app: App, private val message: (String) -> Unit) {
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

    fun say(text: Int, vararg values: Any) = message(app.getString(text, *values))

    fun say(text: String) = message(text)

    fun toggleSaved(store: Store, itemId: String, saved: Boolean) = save {
        store.setSaved(itemId, !saved)
        say(if (saved) R.string.app_unsaved_toast else R.string.app_saved_toast)
    }

    fun markAllRead(store: Store, publicationId: String, name: String) = save {
        store.markPublicationRead(publicationId)
        say(R.string.today_marked_all_read, name)
    }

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
        Nav(stack, app) { text ->
            app.scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(text)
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
    val onTab = tabs.any { it.first == current }

    CompositionLocalProvider(LocalNow provides now) {
        Box(Modifier.fillMaxSize().background(palette.bg)) {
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
                entryProvider = entryProvider {
                    entry<TodayTab>(metadata = isTab) { TodayScreen(nav) }
                    entry<SavedTab>(metadata = isTab) { SavedScreen(nav) }
                    entry<PublicationsTab>(metadata = isTab) { PublicationsScreen(nav) }
                    entry<SettingsTab>(metadata = isTab) { SettingsScreen(nav) }
                    entry<Reader> { ReaderScreen(it, nav) }
                    entry<Story>(
                        metadata = NavDisplay.transitionSpec {
                            // Today stays behind until the player covers it.
                            fadeIn(tween(FAST)) + scaleIn(tween(SLOW, easing = Ease), .1f, ring()) togetherWith
                                ExitTransition.KeepUntilTransitionsFinished
                        } + NavDisplay.popTransitionSpec {
                            fadeIn(tween(FAST)) togetherWith
                                scaleOut(tween(ARRIVE, easing = Ease), .1f, ring()) + fadeOut(tween(MEDIUM, 80))
                        },
                    ) { StoryScreen(it, nav) }
                    entry<Licences> { LicencesScreen(nav) }
                },
            )
            // Text that scrolls under the clock is not readable, and makes the clock unreadable too.
            if (current !is Story) {
                Box(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing)
                        .background(palette.bg),
                )
            }
            AnimatedVisibility(
                onTab, Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(fade) + slideInVertically { it / 2 }, exit = fadeOut(fade) + slideOutVertically { it / 2 },
            ) {
                Box {
                    Bar(Modifier.selectableGroup()) {
                        for ((key, label, icon) in tabs) {
                            val selected = key == current
                            BarItem(
                                icon, stringResource(label), if (selected) palette.accent else palette.faint,
                                Modifier.selectable(selected, role = Role.Tab) { nav.tab(key) },
                            )
                        }
                    }
                }
            }
            SnackbarHost(
                snackbar,
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 80.dp).widthIn(max = 520.dp),
            ) { Snackbar(it, shape = ControlShape, containerColor = palette.text, contentColor = palette.bg) }
        }
    }
}
