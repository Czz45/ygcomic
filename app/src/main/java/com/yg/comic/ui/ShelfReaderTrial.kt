package com.yg.comic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.yg.comic.data.BookRepository
import com.yg.comic.data.SettingsStore
import com.yg.comic.ui.reader.ReaderScreen
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.nav.core.NavBackStack
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.transition.NavTransitions

// Set false to keep the original AndroidX/Compose cover transition.
internal const val USE_MIUIX_SHELF_READER_TRIAL = true

@Serializable
internal sealed interface ShelfReaderRoute : NavKey {
    @Serializable data object Shelf : ShelfReaderRoute
    @Serializable data class Book(val id: Long) : ShelfReaderRoute
    @Serializable data class NextBook(val id: Long) : ShelfReaderRoute
}

@Composable
internal fun ShelfReaderTrial(
    stack: NavBackStack,
    repo: BookRepository,
    store: SettingsStore,
    onOpenTtsSettings: () -> Unit,
    shelf: @Composable () -> Unit,
) {
    fun closeReader() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }
    fun openNext(id: Long) {
        if (stack.size > 1) stack[stack.lastIndex] = ShelfReaderRoute.NextBook(id)
    }
    val reader: @Composable (Long) -> Unit = { id ->
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            ReaderScreen(
                repo = repo,
                store = store,
                bookId = id,
                onBack = ::closeReader,
                onOpenBook = ::openNext,
                onOpenTtsSettings = onOpenTtsSettings,
                externalCoverExpansion = true,
            )
        }
    }
    NavDisplay(
        backStack = stack,
        modifier = Modifier.fillMaxSize(),
        onBack = ::closeReader,
        transition = NavTransitions.None,
        effects = NavDisplayEffects(dimAmount = 0f, backdropColor = Color.Black),
    ) {
        entry<ShelfReaderRoute.Shelf> { shelf() }
        entry<ShelfReaderRoute.Book>(transition = NavTransitions.Expansion) { reader(it.id) }
        entry<ShelfReaderRoute.NextBook> { reader(it.id) }
    }
}
