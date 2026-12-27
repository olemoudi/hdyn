package es.makensi.hdyn.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * What a screen had on it, for when the user comes back: the last answer of each slow calculation (or the list would
 * start empty and lose its scroll) and where each map was looking. In memory, per screen, dropped when it is closed.
 */
object KeptScreens {
    private val screens = HashMap<String, MutableMap<String, Any>>()
    fun of(screen: String): MutableMap<String, Any> = screens.getOrPut(screen) { HashMap() }
    fun close(screen: String) { screens.remove(screen) }
}

val LocalKept = staticCompositionLocalOf<MutableMap<String, Any>> { HashMap() }

/**
 * The result of [block], worked out again when [keys] change; meanwhile, and on coming back to the screen, the last
 * one. A null from [block] means "not yet".
 */
@Composable
fun <T : Any> loaded(name: String, vararg keys: Any?, block: suspend () -> T?): State<T?> {
    val kept = LocalKept.current
    @Suppress("UNCHECKED_CAST")
    val state = remember(kept, name) { mutableStateOf(kept[name] as T?) }
    LaunchedEffect(kept, name, *keys) { block()?.let { state.value = it; kept[name] = it } }
    return state
}
