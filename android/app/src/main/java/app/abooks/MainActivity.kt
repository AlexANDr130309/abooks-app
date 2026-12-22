package app.abooks

import android.content.Intent
import android.os.Bundle
import androidx.activity.*
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import org.json.*

class MainActivity : ComponentActivity() {
    private val updater by viewModels<UpdateModel>()
    private var show by mutableIntStateOf(0)
    private var requested by mutableStateOf("app.abooks.PLAYER")
    override fun onStart() {
        super.onStart()
        updater.check(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action in listOf("app.abooks.PLAYER", "app.abooks.SERIES", "app.abooks.AUTHOR")) {
            requested = intent.action ?: "app.abooks.PLAYER"
            show++
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) onNewIntent(intent)
        setContent {
            val theme by Shelf.theme.collectAsState()
            ReaderTheme(theme) { dark ->
                LaunchedEffect(dark) {
                    val style = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0,0)
                    enableEdgeToEdge(style,style)
                }
                Reader(show,dark,requested)
                UpdateDialog(updater)
            }
        }
    }
}

private val tabs = listOf("Каталог","Библиотека","Позже")
private val icons = listOf(R.drawable.ic_catalog,R.drawable.ic_library,R.drawable.ic_time)

@Composable
fun Reader(show:Int, dark:Boolean, requested:String = "app.abooks.PLAYER") {
    val context = LocalContext.current
    val library by Shelf.state.collectAsStateWithLifecycle()
    val now = Playback.state.collectAsStateWithLifecycle().value
    val downloads by Downloads.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var destinations by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var authorChoices by remember { mutableStateOf<Book?>(null) }
    var theme by remember { mutableStateOf(false) }
    var genres by remember { mutableStateOf(false) }
    var genre by remember { mutableStateOf<Genre?>(null) }
    var query by rememberSaveable(tab) { mutableStateOf("") }
    var offline by rememberSaveable { mutableStateOf(false) }
    var results by remember { mutableStateOf(Results(emptyList(),0)) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var offset by remember { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    val revision by Listening.revision.collectAsStateWithLifecycle()
    var suggestions by remember { mutableStateOf(emptyList<Book>()) }
    LaunchedEffect(library, revision, tab, destinations) {
        if (tab == 0 && destinations.isEmpty()) {
            try {
                suggestions = Listening.recommendations(context, library)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                suggestions = emptyList()
            }
        }
    }
    val featured = remember {
        val data = JSONArray(context.assets.open("featured.json").bufferedReader().use { it.readText() })
        parseBook(data.getJSONObject((java.time.LocalDate.now().toEpochDay()%data.length()).toInt()))
    }
    val route = remember(destinations) { destinations.lastOrNull()?.let { JSONObject(it) } }
    val screen = route?.optString("screen").orEmpty()
    val authorName = route?.optString("name").orEmpty()
    val book = remember(route) { route?.optJSONObject("book")?.let(::parseBook) }
    fun navigate(screen: String, book: Book? = null, name: String? = null) {
        val destination = JSONObject().put("screen", screen).put("book", book?.toJson()).put("name", name).toString()
        if (destinations.lastOrNull() != destination) destinations = ArrayList(destinations + destination)
    }
    fun pop() {
        if (destinations.isNotEmpty()) destinations = ArrayList(destinations.dropLast(1))
    }
    val open: (Book) -> Unit = { navigate("book", it) }
    val openTitle: (Book) -> Unit = { navigate(if (it.cycle.isBlank()) "book" else "series", it) }
    val openAuthor: (Book) -> Unit = { b ->
        when (b.authors.size) {
            0 -> if (b.author.isNotBlank()) navigate("author", b, b.author)
            1 -> navigate("author", b, b.authors.single())
            else -> authorChoices = b
        }
    }
    val play = { navigate("player") }
    LaunchedEffect(show) {
        if (show > 0 && now.book != null) when (requested) {
            "app.abooks.SERIES" -> openTitle(now.book)
            "app.abooks.AUTHOR" -> openAuthor(now.book)
            else -> play()
        }
    }
    var savedMetadata by remember { mutableStateOf<Map<Int, Book>>(emptyMap()) }
    LaunchedEffect(library) {
        try {
            savedMetadata = Catalog.withRelationships(context, (library.books + library.later).distinctBy(Book::id))
                .associateBy(Book::id)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { savedMetadata = emptyMap() }
    }
    LaunchedEffect(tab,query,genre,offline) {
        list.scrollToItem(0)
        offset = 0
    }
    LaunchedEffect(query,genre,offset,tab,reload) {
        if (tab != 0) return@LaunchedEffect
        failed = false
        loading = true
        if (offset == 0) {
            results = Results(emptyList(),0)
            if (query.isNotEmpty()) delay(320)
        }
        try {
            val next = Catalog.search(context,query,genre?.slug,offset)
            results = if(offset == 0) next else next.copy(items = results.items + next.items)
        } catch(e:CancellationException) { throw e }
        catch(_:Exception){ failed = true }
        loading = false
    }
    val back = {
        when {
            destinations.isNotEmpty() -> pop()
            query.isNotEmpty() -> query = ""
            else -> genre = null
        }
    }
    BackHandler(destinations.isNotEmpty() || query.isNotEmpty() || (tab==0 && genre!=null)) { back() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        if(screen=="player" && now.book != null) {
            PlayerScreen(now, { pop() }, { open(now.book) }, { openTitle(now.book) }, { openAuthor(now.book) })
        } else {
            Box(Modifier.weight(1f)) {
                if(screen=="book" && book != null) key(book.id) {
                    Details(book, library, downloads[book.id], { pop() }, play, openTitle, openAuthor)
                }
                else if(screen=="author") key(authorName) {
                    AuthorScreen(authorName, book, library, downloads, { pop() }, open, openTitle, openAuthor)
                }
                else if(screen=="series" && book != null) key(book.id) {
                    SeriesScreen(book, library, downloads, { pop() }, open, openAuthor)
                }
                else Column {
                    Row(Modifier.fillMaxWidth().padding(20.dp,12.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text(if(tab==2) "Послушать позже" else tabs[tab], Modifier.weight(1f),
                            fontSize=30.sp, fontWeight=bold, letterSpacing=(-1).sp, lineHeight=34.sp)
                        RoundButton(if(dark) R.drawable.ic_moon else R.drawable.ic_sun,"Оформление") {theme=true}
                    }
                    Row(Modifier.padding(horizontal=20.dp).fillMaxWidth().clip(CircleShape)
                        .background(colors.surfaceContainerHigh).padding(start=18.dp,end=4.dp).height(54.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Glyph(R.drawable.ic_search, tint=muted)
                        BasicTextField(query,{query=it.take(200)},Modifier.weight(1f).padding(horizontal=10.dp),
                            singleLine=true,textStyle=TextStyle(colors.onSurface,16.sp),cursorBrush=SolidColor(colors.primary),
                            decorationBox={ field ->
                                if (query.isEmpty()) Caption("Название, автор или чтец")
                                field()
                            })
                        if(query.isNotEmpty()) IconButton({query=""}) {Glyph(R.drawable.ic_close,"Очистить")}
                        if(tab==0) IconButton({genres=true}) {Glyph(R.drawable.ic_filter,"Жанры")}
                    }
                    val items = if(tab==0) results.items else
                        (if(tab==1) library.books else library.later).map { savedMetadata[it.id] ?: it }.filter { b ->
                            (tab!=1 || !offline || downloads[b.id]?.complete==true) &&
                                listOf(b.title,b.author,b.narrator,b.cycle).joinToString(" ").contains(query,true)
                        }
                    val groups = items.groupBy { b -> if (b.cycle.isBlank()) "book:${b.id}" else b.seriesKey() }
                    LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(16.dp,16.dp)) {
                        if(tab==0 && genre!=null) item {
                            InputChip(true,{genre=null},{Text(genre!!.title)}, trailingIcon={Glyph(R.drawable.ic_close,"Все жанры",18.dp)})
                        }
                        if (tab == 0 && query.isBlank() && genre == null) {
                            item {
                                val current = now.book
                                if (current != null && now.fraction < 1f) {
                                    Feature(current, true, play, { openTitle(current) }, openAuthor)
                                } else {
                                    Feature(featured, false, { open(featured) }, { openTitle(featured) }, openAuthor)
                                }
                            }
                            if (suggestions.isNotEmpty()) {
                                item { Heading("Рекомендации", Modifier.padding(5.dp, 14.dp)) }
                                items(suggestions, key = { "suggestion:${it.id}" }) { suggestion ->
                                    BookRow(suggestion, library.saved(suggestion.id), downloads[suggestion.id], true,
                                        { open(suggestion) }, { Shelf.later(suggestion) },
                                        { openTitle(suggestion) }, openAuthor)
                                }
                            }
                        }
                        if(tab==1 && query.isEmpty() && now.book!=null && !offline) item {
                            Feature(now.book,true,play,{ openTitle(now.book) },openAuthor)
                        }
                        if(tab==1) item {
                            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                FilterChip(!offline,{offline=false},{Text("Все книги")})
                                FilterChip(offline,{offline=true},{Text("Скачанные")})
                            }
                        }
                        if(tab==0) item {
                            Heading(if(query.isEmpty() && genre==null) "Новинки" else if(loading) "Поиск" else
                                amount(results.total,"книга","книги","книг"), Modifier.padding(5.dp,14.dp))
                        }
                        groups.forEach { (key, books) ->
                            val first = books.first()
                            if (first.cycle.isNotBlank()) {
                                item("header:$key") { SeriesHeading(first) { openTitle(first) } }
                                items(editions(books), key = { "edition:${it.books.first().id}" }) { group ->
                                    EditionRow(group, null, library, downloads, true, open, openTitle, openAuthor)
                                }
                            } else item("book:${first.id}") {
                                BookRow(first, library.saved(first.id), downloads[first.id], tab==0,
                                    { open(first) }, { Shelf.later(first) }, { openTitle(first) }, openAuthor)
                            }
                        }
                        item {
                            Box(Modifier.fillMaxWidth().padding(16.dp),contentAlignment=Alignment.Center) {
                                when {
                                    tab==0 && failed -> TextButton({reload++}) { Text("Не удалось загрузить. Повторить") }
                                    tab==0 && loading -> CircularProgressIndicator()
                                    items.isEmpty() -> Column(horizontalAlignment=Alignment.CenterHorizontally) {
                                        Spacer(Modifier.height(32.dp))
                                        Glyph(icons[tab],size=42.dp,tint=colors.primary)
                                        Spacer(Modifier.height(12.dp))
                                        Text(when {
                                            query.isNotEmpty() || tab==0 -> "Ничего не найдено"
                                            tab==2 -> "Здесь будут отложенные книги"
                                            offline -> "Пока нет скачанных книг"
                                            else -> "Библиотека пока пуста"
                                        })
                                        if(tab!=0) TextButton({tab=0}) {Text("В каталог")}
                                    }
                                    tab==0 && items.size < results.total -> {
                                        LaunchedEffect(items.size) { offset=items.size }
                                        TextButton({offset=items.size}) {Text("Ещё книги")}
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if(now.book!=null) Row(Modifier.padding(12.dp,4.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(colors.primaryContainer).clickable {play()}.padding(12.dp,8.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Binding(now.book,34.dp)
                Column(Modifier.weight(1f)) {
                    Title(now.book.title, Modifier.clickable(onClickLabel = "Открыть книгу или серию") { openTitle(now.book) }, lines=1)
                    AuthorLink(now.book, openAuthor, lines = 1)
                    Caption("Глава ${now.chapter+1}  ·  ${timecode(now.position)}")
                }
                PlayButton(now.playing,48.dp,Playback::toggle)
            }
            if(destinations.isEmpty()) NavigationBar(containerColor=colors.background,windowInsets=WindowInsets(0)) {
                tabs.forEachIndexed { index,name ->
                    NavigationBarItem(tab==index,{tab=index},{Glyph(icons[index])},label={Text(name)})
                }
            }
        }
    }
    authorChoices?.let { choice ->
        Sheet("Авторы", { authorChoices = null }) {
            LazyColumn(Modifier.heightIn(max = 440.dp)) {
                items(choice.authors.distinct()) { name ->
                    SheetRow(name) { authorChoices = null; navigate("author", choice, name) }
                }
            }
        }
    }
    if(theme) Sheet("Оформление",{theme=false}) {
        mapOf("system" to "Как в системе","light" to "Светлая","dark" to "Тёмная").forEach { (key,title) ->
            SheetRow(title,Shelf.theme.value==key) {Shelf.setTheme(key); Widgets.update(context); theme=false}
        }
    }
    if(genres) Sheet("Жанры",{genres=false}) {
        var all by remember { mutableStateOf<List<Genre>?>(null) }
        LaunchedEffect(Unit) { all=runCatching { Catalog.genres(context) }.getOrDefault(emptyList()) }
        LazyColumn(Modifier.fillMaxHeight(.73f)) {
            item { SheetRow("Все жанры",genre==null){genre=null;genres=false} }
            items(all.orEmpty()) { g -> SheetRow(g.title,genre==g){genre=g;genres=false} }
            if(all==null) item { CircularProgressIndicator() }
            else if(all.isNullOrEmpty()) item { Caption("Жанры недоступны") }
        }
    }
}

@Composable
private fun Feature(b:Book,resume:Boolean,open:()->Unit,openTitle:()->Unit,openAuthor:(Book)->Unit) {
    val accent = colors.primary
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(30.dp)).background(colors.primaryContainer)
        .clickable(onClick=open).padding(20.dp,18.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Glyph(R.drawable.ic_wave,size=18.dp,tint=accent)
                Text(if(resume) "  Продолжить" else "  Книга дня",color=accent,fontSize=14.sp,fontWeight=bold)
            }
            Spacer(Modifier.height(10.dp))
            Text(b.title,Modifier.clickable(onClickLabel = "Открыть книгу или серию", onClick = openTitle),fontWeight=bold,fontSize=23.sp,lineHeight=25.sp,letterSpacing=(-.6).sp,maxLines=3,
                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            AuthorLink(b,openAuthor,Modifier.padding(top=4.dp))
            Spacer(Modifier.height(12.dp))
            if(resume) LinearProgressIndicator({Playback.progress(b.id)},Modifier.fillMaxWidth())
            else Row(verticalAlignment=Alignment.CenterVertically) {
                Glyph(R.drawable.ic_audio,size=17.dp,tint=accent)
                Caption("  "+bookTime(b.durationSec),color=accent)
            }
        }
        Binding(b,100.dp,hero=true)
    }
}

@Composable
internal fun BookRow(b:Book,saved:Boolean,download:Download?,catalog:Boolean,open:()->Unit,save:()->Unit,
    openTitle:()->Unit,openAuthor:(Book)->Unit,showNumber:Boolean=false,selected:Boolean=false) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .background(if(selected) colors.primaryContainer else Color.Transparent)
        .clickable(onClickLabel = "О книге", onClick=open)
        .padding(start=5.dp,top=9.dp,bottom=9.dp),verticalAlignment=Alignment.CenterVertically) {
        Binding(b,76.dp)
        Column(Modifier.weight(1f).padding(start=16.dp,end=4.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            if(showNumber) Caption(b.cycleNumber?.let { "Книга $it" } ?: "Без номера", color = colors.primary)
            Title(b.title, Modifier.clickable(onClickLabel = "Открыть книгу или серию", onClick = openTitle))
            AuthorLink(b, openAuthor)
            if(b.narrator.isNotBlank()) Caption("Читает "+b.narrator)
            val info = when {
                download?.complete==true -> "Скачано"
                download!=null -> "Загрузка ${(download.progress*100).toInt()}%"
                else -> bookTime(b.durationSec)
            }
            if(info.isNotEmpty()) Caption(info,color=colors.primary)
            if(!catalog && Playback.progress(b.id)>0) LinearProgressIndicator({Playback.progress(b.id)},Modifier.fillMaxWidth())
        }
        IconButton(save) {Glyph(if(saved) R.drawable.ic_marked else R.drawable.ic_mark,
            if(saved) "Убрать из отложенных" else "Послушать позже",22.dp,if(saved) colors.primary else muted)}
    }
}
