package app.abooks

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*

@Composable
fun Details(original:Book,library:Library,download:Download?,close:()->Unit,player:()->Unit,
    openSeries:(Book)->Unit,openAuthor:(Book)->Unit) {
    val id=original.id
    val stored=remember(id){Shelf.voices(id)}
    var book by remember(id){mutableStateOf(original.copy(description = Shelf.book(id)?.description ?: original.description))}
    var voices by remember(id){mutableStateOf(stored)}
    var choice by remember(id){mutableStateOf(stored.firstOrNull()?.voiceId)}
    var retry by remember{mutableIntStateOf(0)}
    var error by remember{mutableStateOf<String?>(null)}
    var confirm by remember{mutableStateOf("")}
    var chapters by remember{mutableStateOf(false)}
    val notification=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){}
    LaunchedEffect(id,retry){
        error=null
        try {
            val result=Catalog.manifest(book)
            book=result.book
            voices=(result.voices+stored).distinctBy{it.voiceId}
        } catch(e:java.io.IOException){error=e.message ?: "Нет связи с каталогом"}
        catch(e:Exception){error="Не удалось загрузить главы"}
    }
    val voice=voices.find{it.voiceId==choice} ?: voices.firstOrNull()
    val saved=library.saved(id)
    Row(Modifier.fillMaxWidth().padding(16.dp,6.dp),horizontalArrangement=Arrangement.SpaceBetween){
        RoundButton(R.drawable.ic_back,"Назад",click=close)
        RoundButton(if(saved) R.drawable.ic_marked else R.drawable.ic_mark,
            if(saved) "Убрать из отложенных" else "Послушать позже",tint=colors.primary){Shelf.later(book)}
    }
    Column(Modifier.fillMaxSize().padding(top=62.dp).verticalScroll(rememberScrollState()).padding(20.dp,8.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)){
        Binding(book,138.dp,hero=true)
        Spacer(Modifier.height(2.dp))
        Text(book.title, if(book.cycle.isNotBlank()) Modifier.clickable(onClickLabel = "Открыть серию") { openSeries(book) }
            else Modifier, fontSize=25.sp,lineHeight=29.sp,fontWeight=bold,textAlign=TextAlign.Center)
        AuthorLink(book,openAuthor,lines=4)
        if(book.durationSec>0) Caption(bookTime(book.durationSec))
        if(book.cycle.isNotBlank()) {
            SeriesHeading(book) { openSeries(book) }
            book.cycleNumber?.let { Caption("Книга $it в серии", color=colors.primary) }
        }
        if(voices.size>1) LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            items(voices){v->FilterChip(voice==v,{choice=v.voiceId},
                {Text(v.narrator.ifBlank{"Озвучка ${v.voiceId}"} + if(download?.voiceId==v.voiceId) " ↓" else "")})}
        } else (voice?.narrator ?: book.narrator).takeIf{it.isNotBlank()}?.let{Caption("Читает $it",lines=2)}
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Button({voice?.let{ Playback.play(book,it);player() }},Modifier.weight(1f).height(56.dp),enabled=voice!=null){
                Glyph(R.drawable.ic_play)
                Text(if(Playback.progress(id)>0) "  Продолжить" else "  Слушать",fontSize=17.sp)
            }
            if(download==null) FilledTonalIconButton({
                if(android.os.Build.VERSION.SDK_INT>=33) notification.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                voice?.let{Downloads.start(book,it)}
            },Modifier.size(56.dp),enabled=voice!=null){Glyph(R.drawable.ic_download,"Скачать для офлайн")}
        }
        if(voice==null && error==null) LinearProgressIndicator()
        if(error!=null && voice==null) {
            Text(error!!,color=colors.error)
            TextButton({retry++}){Text("Повторить")}
        }
        if(download!=null){
            val name=voices.find{it.voiceId==download.voiceId}?.narrator
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Title(if(download.complete) "Скачано" else "Загрузка ${(download.progress*100).toInt()}%")
                    if(name!=null) Caption(name)
                    if(!download.complete) LinearProgressIndicator({download.progress})
                    download.error?.let{Caption(it,lines=2,color=colors.error)}
                }
                if(!download.complete) IconButton({if(download.active) Downloads.cancel(id) else Downloads.resume(id)}){
                    Glyph(if(download.active) R.drawable.ic_pause else R.drawable.ic_download,
                        if(download.active) "Приостановить" else "Докачать")
                }
                IconButton({confirm="files"}){Glyph(R.drawable.ic_trash,"Удалить файлы")}
            }
        }
        val added=library.contains(id)
        OutlinedButton({if(added) confirm="book" else Shelf.add(book)},Modifier.fillMaxWidth().height(50.dp)){
            Glyph(if(added) R.drawable.ic_check else R.drawable.ic_plus)
            Text(if(added) "  В библиотеке" else "  Добавить в библиотеку")
        }
        SheetRow(if(saved) "Убрать из отложенных" else "Послушать позже",saved,R.drawable.ic_time){Shelf.later(book)}
        if(voice!=null) SheetRow(amount(voice.tracks.size,"глава","главы","глав"),icon=R.drawable.ic_chapters){chapters=true}
        if(book.genre.isNotBlank()) Caption(book.genre,Modifier.fillMaxWidth(),3,colors.primary)
        if(book.description.isNotBlank()) Text(book.description,Modifier.fillMaxWidth(),lineHeight=24.sp)
        Spacer(Modifier.height(20.dp))
    }
    if(chapters && voice!=null) Chapters(voice,0,{chapters=false}) {i->
        Playback.play(book,voice)
        Playback.chapter(i)
        chapters=false
        player()
    }
    if(confirm!="") AlertDialog({confirm=""},title={Text(if(confirm=="files") "Удалить аудиофайлы?" else "Убрать книгу?")},
        text={Text(if(confirm=="files") "Книга останется в библиотеке." else "Книга и её загрузки будут удалены. Закладки и позиция сохранятся.")},
        confirmButton={TextButton({
            if(download!=null) Downloads.remove(id)
            if(confirm=="book"){ Playback.forget(id);Shelf.remove(book);close() }
            confirm=""
        }){Text("Удалить")}},dismissButton={TextButton({confirm=""}){Text("Отмена")}})
}
