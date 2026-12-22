package app.abooks

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlin.math.*

@Composable
fun Chapters(voice:Voice,index:Int,close:()->Unit,pick:(Int)->Unit) {
    Sheet("Главы",close){
        LazyColumn(Modifier.fillMaxHeight(.72f),state=rememberLazyListState(index)){
            itemsIndexed(voice.tracks){i,t-> SheetRow(chapterName(t,i),i==index){pick(i)} }
        }
    }
}

@Composable
fun PlayerScreen(now:Playing,close:()->Unit,details:()->Unit,openTitle:()->Unit,openAuthor:()->Unit) {
    val book=now.book ?: return
    val voice=now.voice ?: return
    val marks by Playback.marks.collectAsState()
    var panel by remember{mutableStateOf("")}
    val dismiss={panel=""}
    val speed=now.speed.toString().removeSuffix(".0")+"×"
    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter) {
        val width=minOf(maxWidth,500.dp)
        val artwork=minOf(width*.51f,((maxHeight-485.dp)*.65f).coerceIn(108.dp,245.dp))
        Column(Modifier.width(width).verticalScroll(rememberScrollState()).padding(horizontal=22.dp,vertical=8.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                RoundButton(R.drawable.ic_down,"Свернуть",Color.Transparent,iconSize=28.dp,click=close)
                Text("Сейчас играет",fontSize=16.sp,fontWeight=bold)
                RoundButton(R.drawable.ic_more,"О книге",Color.Transparent,click=details)
            }
            Spacer(Modifier.height(20.dp))
            Binding(book,artwork,Modifier.clickable(onClick=details),true)
            Spacer(Modifier.height(26.dp))
            Text(book.title,Modifier.clickable(onClickLabel = "Открыть книгу или серию", onClick = openTitle),fontSize=25.sp,fontWeight=bold,letterSpacing=(-.6).sp,lineHeight=29.sp,
                textAlign=TextAlign.Center,maxLines=2,overflow=TextOverflow.Ellipsis)
            AuthorLink(book,{openAuthor()},Modifier.padding(top=6.dp))
            Row(Modifier.clip(CircleShape).clickable{ panel="chapters" }.padding(12.dp,12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                val track=voice.tracks.getOrNull(now.chapter)
                val label=track?.title?.takeUnless{it.isBlank() || it.toIntOrNull()!=null}
                Text(label ?: "Глава ${now.chapter+1} из ${voice.tracks.size}",Modifier.weight(1f,false),color=colors.primary,
                    fontWeight=bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                Glyph(R.drawable.ic_down,size=20.dp,tint=colors.primary)
            }
            Wave(now)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().height((width*.24f).coerceIn(72.dp,104.dp)),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                listOf(-30,0,30).forEach { n ->
                    val main=n==0
                    Box(Modifier.weight(if(main)1.34f else 1f).fillMaxHeight().clip(RoundedCornerShape(32))
                        .background(if(main) colors.primary else colors.primaryContainer)
                        .clickable{if(main) Playback.toggle() else Playback.skip(n)},contentAlignment=Alignment.Center) {
                        if(main) {
                            if(now.loading) CircularProgressIndicator(Modifier.size(52.dp),color=colors.onPrimary,strokeWidth=2.dp)
                            Glyph(if(now.playing) R.drawable.ic_pause else R.drawable.ic_play,
                                if(now.playing)"Пауза" else "Слушать",38.dp,colors.onPrimary)
                        } else {
                            Glyph(if(n<0) R.drawable.ic_replay else R.drawable.ic_forward,
                                if(n<0)"Назад на 30 секунд" else "Вперёд на 30 секунд",35.dp,colors.onPrimaryContainer)
                            Text("30",Modifier.offset(y=3.dp),colors.onPrimaryContainer,13.sp,fontWeight=bold)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth().height(54.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).background(colors.surfaceContainerLowest)
                    .clickable{panel="speed"},contentAlignment=Alignment.Center){Text(speed,color=colors.primary,fontWeight=bold)}
                Box(Modifier.weight(1.34f).fillMaxHeight().clip(CircleShape).background(colors.surfaceContainerLowest)
                    .clickable{panel="sleep"},contentAlignment=Alignment.Center){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Glyph(R.drawable.ic_moon,"Таймер сна",21.dp,colors.primary)
                        if(now.sleepMinutes!=0) Caption(if(now.sleepMinutes<0)" Глава" else " ${now.sleepMinutes} м",color=colors.primary)
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).background(colors.surfaceContainerLowest)
                    .clickable{Playback.bookmark();panel="marks"},contentAlignment=Alignment.Center){
                    Glyph(R.drawable.ic_mark_add,"Добавить закладку",24.dp,colors.primary)
                }
            }
            now.error?.let{ Text(it,color=colors.error,modifier=Modifier.padding(top=12.dp)) }
            Spacer(Modifier.height(22.dp))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton({panel="chapters"}){Glyph(R.drawable.ic_chapters);Text("  Главы")}
                TextButton({panel="marks"}){Glyph(R.drawable.ic_mark,size=20.dp);Text("  Закладки"+if(marks.isEmpty()) "" else " · ${marks.size}")}
            }
        }
    }
    when(panel){
        "chapters"->Chapters(voice,now.chapter,dismiss){ Playback.chapter(it);dismiss() }
        "marks"->Sheet("Закладки",dismiss){
            if(marks.isEmpty()) SheetRow("Добавить на ${timecode(now.position)}",icon=R.drawable.ic_mark_add){Playback.bookmark()}
            LazyColumn(Modifier.heightIn(max=400.dp)){
                items(marks){m-> Row(verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){ SheetRow("Глава ${m.chapter+1}  ·  ${timecode(m.position)}",icon=R.drawable.ic_play){
                        Playback.chapter(m.chapter,m.position);dismiss()
                    }}
                    IconButton({Playback.remove(m)}){Glyph(R.drawable.ic_trash,"Удалить закладку")}
                }}
            }
        }
        "speed"->Sheet("Скорость",dismiss){
            LazyColumn{ items((2..12).toList()){n->val v=n/4f
                SheetRow(v.toString().removeSuffix(".0")+"×",v==now.speed){Playback.speed(v);dismiss()}
            }}
        }
        "sleep"->Sheet("Таймер сна",dismiss){
            LazyColumn{ items(listOf(0,-1,5,10,15,30,45,60,90)){m->
                SheetRow(when(m){0->"Выключен";-1->"До конца главы";else->"$m мин"},m==now.sleepMinutes){Playback.sleep(m);dismiss()}
            }}
        }
    }
}

@Composable
private fun Wave(now:Playing) {
    val length=now.duration.coerceAtLeast(0)
    var scrub by remember(now.key,now.chapter){mutableStateOf<Float?>(null)}
    val progress=scrub ?: (now.position.toFloat()/length.coerceAtLeast(1)).coerceIn(0f,1f)
    val color=colors.primary
    val rest=colors.outlineVariant
    fun seek(f:Float){if(length>0) Playback.seek((f*length).toLong());scrub=null}
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Caption(timecode(if(scrub!=null)(progress*length).toLong() else now.position),color=colors.onSurface)
        Canvas(Modifier.weight(1f).height(48.dp)
            .semantics{contentDescription="Позиция в главе";progressBarRangeInfo=ProgressBarRangeInfo(progress,0f..1f)
                setProgress{seek(it);true}}
            .pointerInput(length){detectTapGestures{seek(it.x/size.width)}}
            .pointerInput(length){detectHorizontalDragGestures(onDragEnd={scrub?.let{seek(it)}},onDragCancel={scrub=null}){
                change,_->scrub=(change.position.x/size.width).coerceIn(0f,1f)
            }}) {
            val x=size.width*progress
            val gap=8.dp.toPx()
            if(x+gap<size.width)drawLine(rest,Offset(x+gap,center.y),Offset(size.width,center.y),4.dp.toPx(),StrokeCap.Round)
            val path=Path()
            for(i in 0..(x-gap).toInt() step 2){
                val y=center.y+sin(i/5.dp.toPx())*3.dp.toPx()
                if(i==0) path.moveTo(0f,y) else path.lineTo(i.toFloat(),y)
            }
            drawPath(path,color,style=Stroke(4.dp.toPx(),cap=StrokeCap.Round))
            drawLine(color,Offset(x,center.y-gap*1.35f),Offset(x,center.y+gap*1.35f),4.dp.toPx(),StrokeCap.Round)
        }
        Caption(if(length>0) timecode(length) else "–:––",color=colors.onSurface)
    }
}
