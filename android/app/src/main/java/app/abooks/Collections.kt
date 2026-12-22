package app.abooks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import java.text.Collator
import java.util.Locale

internal fun catalogIdentity(value: String) =
    value.lowercase(Locale.ROOT).replace('ё', 'е').trim().replace(Regex("\\s+"), " ")

internal fun Book.seriesKey(): String = seriesId?.let { "series:$it" }
    ?: "cycle:${catalogIdentity(cycle)}:${authors.map(::catalogIdentity).sorted().joinToString("|")}"

internal data class BookEditions(val books: List<Book>) {
    val number get() = books.first().cycleNumber
    fun preferred(selected: Int?, library: Library, downloads: Map<Int, Download>): Book =
        books.firstOrNull { it.id == selected }
            ?: books.firstOrNull { downloads[it.id]?.complete == true }
            ?: books.firstOrNull { library.contains(it.id) }
            ?: books.first()
}

private val russian = Collator.getInstance(Locale.forLanguageTag("ru"))

internal fun editions(books: List<Book>): List<BookEditions> = books
    .groupBy { Pair(it.cycleNumber, catalogIdentity(it.title)) }
    .values.map(::BookEditions)
    .sortedWith { a, b ->
        val byNumber = (a.number ?: Int.MAX_VALUE).compareTo(b.number ?: Int.MAX_VALUE)
        if (byNumber != 0) byNumber else russian.compare(a.books.first().title, b.books.first().title)
    }

internal fun seriesGroups(books: List<Book>): List<List<Book>> = books
    .filter { it.cycle.isNotBlank() }
    .groupBy { it.seriesKey() }
    .values.sortedWith { a, b -> russian.compare(a.first().cycle, b.first().cycle) }

@Composable
fun AuthorLink(book: Book, open: (Book) -> Unit, modifier: Modifier = Modifier, lines: Int = 2) {
    if (book.author.isNotBlank()) {
        Caption(book.author, modifier.clickable(onClickLabel = "Открыть автора") { open(book) },
            lines, colors.primary)
    }
}

@Composable
fun SeriesHeading(book: Book, count: Int? = null, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(18.dp))
        .background(colors.surfaceContainerHigh).clickable(onClick = open).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Caption("Серия" + (count?.let { " · " + amount(it, "книга", "книги", "книг") } ?: ""), color = muted)
            Title(book.cycle, lines = 3)
        }
        Glyph(R.drawable.ic_right, "Открыть серию", 22.dp, colors.primary)
    }
}

@Composable
private fun SeriesPreviewRow(book: Book, open: (Book) -> Unit, openSeries: (Book) -> Unit,
    openAuthor: (Book) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .clickable(onClickLabel = "Открыть серию") { openSeries(book) }
        .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Binding(book, 36.dp, Modifier.clickable(onClickLabel = "О книге") { open(book) })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Caption(book.cycleNumber?.let { "Книга $it" } ?: "Без номера", color = colors.primary)
            Title(book.title)
            if (book.authors.size > 1) AuthorLink(book, openAuthor, lines = 1)
        }
        Glyph(R.drawable.ic_right, null, 18.dp, muted)
    }
}

@Composable
internal fun EditionRow(
    group: BookEditions, selected: Int?, library: Library, downloads: Map<Int, Download>,
    showNumber: Boolean, open: (Book) -> Unit, openTitle: (Book) -> Unit, openAuthor: (Book) -> Unit
) {
    val book = group.preferred(selected, library, downloads)
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column {
        BookRow(book, library.saved(book.id), downloads[book.id], !library.contains(book.id),
            { open(book) }, { Shelf.later(book) }, { openTitle(book) }, openAuthor,
            showNumber = showNumber, selected = book.id == selected)
        val alternatives = group.books.filterNot { it.id == book.id }
        if (alternatives.isNotEmpty()) {
            Row(Modifier.padding(start = 96.dp, end = 12.dp, bottom = 8.dp)
                .clip(RoundedCornerShape(16.dp)).background(colors.primaryContainer).clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Caption("Другие озвучки · ${alternatives.size}", color = colors.onPrimaryContainer)
                Spacer(Modifier.width(6.dp))
                Glyph(if (expanded) R.drawable.ic_down else R.drawable.ic_right, null, 16.dp, colors.onPrimaryContainer)
            }
            if (expanded) alternatives.forEach { alternative ->
                BookRow(alternative, library.saved(alternative.id), downloads[alternative.id], !library.contains(alternative.id),
                    { open(alternative) }, { Shelf.later(alternative) }, { openTitle(alternative) }, openAuthor,
                    showNumber = false)
            }
        }
    }
}

private data class CollectionState(val books: List<Book> = emptyList(), val loading: Boolean = true, val failed: Boolean = false)

@Composable
private fun collection(key: String, load: suspend () -> List<Book>): Pair<CollectionState, () -> Unit> {
    var retry by remember(key) { mutableIntStateOf(0) }
    var state by remember(key) { mutableStateOf(CollectionState()) }
    LaunchedEffect(key, retry) {
        state = CollectionState()
        try {
            state = CollectionState(load(), loading = false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            state = CollectionState(loading = false, failed = true)
        }
    }
    return state to { retry++ }
}

@Composable
private fun CollectionHeader(title: String, label: String, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RoundButton(R.drawable.ic_back, "Назад", click = close)
        Text(label, color = muted, fontSize = 14.sp)
    }
    Text(title, Modifier.padding(horizontal = 22.dp, vertical = 6.dp),
        fontSize = 30.sp, lineHeight = 34.sp, letterSpacing = (-0.8).sp, fontWeight = bold)
}

@Composable
private fun CollectionFeedback(state: CollectionState, retry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            state.loading -> CircularProgressIndicator()
            state.failed -> TextButton(retry) { Text("Не удалось загрузить. Повторить") }
            else -> Caption("Книги пока не найдены")
        }
    }
}

@Composable
fun AuthorScreen(
    name: String, anchor: Book?, library: Library, downloads: Map<Int, Download>,
    close: () -> Unit, open: (Book) -> Unit, openSeries: (Book) -> Unit, openAuthor: (Book) -> Unit
) {
    val context = LocalContext.current
    val (state, retry) = collection("author:$name") {
        (Catalog.author(context, name) + listOfNotNull(anchor)).distinctBy { it.id }
    }
    val sections = remember(state.books) { seriesGroups(state.books) }
    val singles = remember(state.books) { editions(state.books.filter { it.cycle.isBlank() }) }
    Column(Modifier.fillMaxSize()) {
        CollectionHeader(name, "Автор", close)
        if (state.loading || state.failed || state.books.isEmpty()) {
            CollectionFeedback(state, retry)
        } else {
            Caption(listOfNotNull(
                amount(sections.sumOf { editions(it).size } + singles.size, "книга", "книги", "книг"),
                sections.size.takeIf { it > 0 }?.let { amount(it, "серия", "серии", "серий") }
            ).joinToString("  ·  "), Modifier.padding(horizontal = 22.dp, vertical = 4.dp))
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp)) {
                if (sections.isNotEmpty()) item { Heading("Серии", Modifier.padding(start = 6.dp, top = 12.dp)) }
                sections.forEachIndexed { index, section ->
                    val works = editions(section)
                    val key = section.first().seriesKey()
                    item("header:$key") {
                        SeriesHeading(section.first(), works.size) { openSeries(section.first()) }
                    }
                    items(works.take(3), key = { "author:$index:${it.books.first().id}" }) { work ->
                        SeriesPreviewRow(work.preferred(null, library, downloads), open, openSeries, openAuthor)
                    }
                    if (works.size > 3) item("all:$key") {
                        TextButton({ openSeries(section.first()) }, Modifier.padding(start = 4.dp)) {
                            Text("Смотреть всю серию")
                            Spacer(Modifier.width(6.dp))
                            Glyph(R.drawable.ic_right, null, 18.dp)
                        }
                    }
                }
                if (singles.isNotEmpty()) {
                    item { Heading("Отдельные книги", Modifier.padding(6.dp, 18.dp)) }
                    collectionRows("single", singles, null, library, downloads, false, open, open, openAuthor)
                }
            }
        }
    }
}

@Composable
fun SeriesScreen(
    anchor: Book, library: Library, downloads: Map<Int, Download>, close: () -> Unit,
    open: (Book) -> Unit, openAuthor: (Book) -> Unit
) {
    val context = LocalContext.current
    val (state, retry) = collection("series:${anchor.id}") { Catalog.series(context, anchor) }
    val works = remember(state.books) { editions(state.books) }
    Column(Modifier.fillMaxSize()) {
        CollectionHeader(anchor.cycle, "Серия", close)
        AuthorLink(anchor, openAuthor, Modifier.padding(horizontal = 22.dp, vertical = 4.dp), 4)
        if (state.loading || state.failed || state.books.isEmpty()) {
            CollectionFeedback(state, retry)
        } else {
            Caption(amount(works.size, "книга", "книги", "книг"), Modifier.padding(horizontal = 22.dp, vertical = 4.dp))
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                collectionRows("series", works, anchor.id, library, downloads, true, open, open, openAuthor)
            }
        }
    }
}

private fun LazyListScope.collectionRows(
    prefix: String, groups: List<BookEditions>, selected: Int?, library: Library, downloads: Map<Int, Download>,
    showNumber: Boolean, open: (Book) -> Unit, openTitle: (Book) -> Unit, openAuthor: (Book) -> Unit
) {
    items(groups, key = { "$prefix:${it.books.first().id}" }) { group ->
        EditionRow(group, selected, library, downloads, showNumber, open, openTitle, openAuthor)
    }
}
