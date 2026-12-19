package app.abooks

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import kotlin.math.*

private val Light = lightColorScheme(
    background = Color(0xFFF8F5FC), onBackground = Color(0xFF211E29),
    surface = Color(0xFFF8F5FC), onSurface = Color(0xFF211E29),
    onSurfaceVariant = Color(0xFF645E70), surfaceContainer = Color(0xFFF0EBF6),
    surfaceContainerHigh = Color(0xFFE9E3F0), surfaceContainerLowest = Color.White,
    primary = Color(0xFF6850A1), onPrimary = Color.White,
    primaryContainer = Color(0xFFEAE0FA), onPrimaryContainer = Color(0xFF49366E),
    secondaryContainer = Color(0xFFE6DBFC), onSecondaryContainer = Color(0xFF42345E),
    outlineVariant = Color(0xFFD8D0E0)
)
private val Dark = darkColorScheme(
    background = Color(0xFF17151D), onBackground = Color(0xFFF7F1FF),
    surface = Color(0xFF17151D), onSurface = Color(0xFFF7F1FF),
    onSurfaceVariant = Color(0xFFC9C0D4), surfaceContainer = Color(0xFF25212D),
    surfaceContainerHigh = Color(0xFF312C3B), surfaceContainerLowest = Color(0xFF292531),
    primary = Color(0xFFCEB7FF), onPrimary = Color(0xFF351E64),
    primaryContainer = Color(0xFF3D3254), onPrimaryContainer = Color(0xFFE6DBFC),
    secondaryContainer = Color(0xFF49396A), onSecondaryContainer = Color(0xFFEAE0FF),
    outlineVariant = Color(0xFF494254)
)
val colors @Composable get() = MaterialTheme.colorScheme
val muted @Composable get() = colors.onSurfaceVariant
val bold = FontWeight.SemiBold

@Composable
fun ReaderTheme(theme: String, content: @Composable (Boolean) -> Unit) {
    val dark = if (theme == "system") isSystemInDarkTheme() else theme == "dark"
    MaterialTheme(colorScheme = if (dark) Dark else Light) {
        Surface(color = colors.background, modifier = Modifier.fillMaxSize()) { content(dark) }
    }
}

@Composable
fun Glyph(@DrawableRes id: Int, label: String? = null, size: Dp = 24.dp, tint: Color = LocalContentColor.current) {
    Icon(painterResource(id), label, Modifier.size(size), tint)
}

@Composable
fun RoundButton(
    @DrawableRes id: Int, label: String, background: Color = colors.surfaceContainerLowest,
    tint: Color = colors.onSurface, size: Dp = 48.dp, iconSize: Dp = 23.dp, click: () -> Unit
) {
    Box(Modifier.size(size).clip(CircleShape).background(background).clickable(onClick = click),
        contentAlignment = Alignment.Center) { Glyph(id, label, iconSize, tint) }
}

@Composable
fun PlayButton(playing: Boolean, size: Dp = 50.dp, click: () -> Unit) {
    RoundButton(if (playing) R.drawable.ic_pause else R.drawable.ic_play,
        if (playing) "Пауза" else "Слушать", colors.primary, colors.onPrimary, size, size * 0.53f, click)
}

@Composable
fun Caption(text: String, modifier: Modifier = Modifier, lines: Int = 1, color: Color = muted) {
    Text(text, modifier, color, 14.sp, maxLines = lines, lineHeight = 19.sp, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 22.sp, fontWeight = bold, letterSpacing = (-0.5).sp, lineHeight = 26.sp)
}

@Composable
fun Title(text: String, modifier: Modifier = Modifier, lines: Int = 2) {
    Text(text, modifier, fontSize = 16.sp, fontWeight = bold, lineHeight = 20.sp,
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable
fun SheetRow(text: String, selected: Boolean = false, icon: Int? = null, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(18.dp))
        .background(if (selected) colors.primaryContainer else Color.Transparent)
        .clickable(onClick = click).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Glyph(icon, tint = colors.primary)
        Text(text, Modifier.weight(1f), fontSize = 16.sp)
        if (selected) Glyph(R.drawable.ic_check, "Выбрано", tint = colors.primary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 22.dp)) {
            Heading(title, Modifier.padding(start = 12.dp, bottom = 16.dp))
            content()
        }
    }
}

private val linen = listOf(0xFF73548E, 0xFF336478, 0xFF863F46, 0xFF35635A, 0xFF8A5639, 0xFF3A4770)

/** A single texture, a bevel, and a paper edge. Only the cover is a GPU layer. */
@Composable
fun Binding(book: Book, width: Dp, modifier: Modifier = Modifier, hero: Boolean = false) {
    val tint = Color(linen[book.id.mod(linen.size)])
    val shape = RoundedCornerShape(width * 0.022f, width * 0.046f, width * 0.046f, width * 0.022f)
    val depth = width * if (hero) .061f else .044f
    Box(modifier.width(width).height(width * 1.43f).graphicsLayer {
        if (width > 54.dp) {
            cameraDistance = 11 * density
            rotationY = if (hero) -11f else -5f
            rotationZ = if (hero) -2f else 0f
        }
    }) {
        Box(Modifier.fillMaxSize().shadow(if (hero) 13.dp else 5.dp, shape)
            .background(tint, shape).drawWithCache {
                val d = depth.toPx()
                val paper = Brush.horizontalGradient(listOf(Color(0xFFA9A197), Color(0xFFFFF8E8),
                    Color(0xFFD6CCBB), Color(0xFFFBF3DB)), size.width - d, size.width)
                onDrawBehind {
                    drawRoundRect(paper, Offset(size.width - d * 1.5f, d * .48f),
                        Size(d * 1.32f, size.height - d * .9f), CornerRadius(d * .3f))
                }
            })
        Box(Modifier.fillMaxSize().padding(end = depth, bottom = depth * .23f)
            .clip(shape).background(tint)) {
            // The embossed edition is also a fallback when a cover is missing or offline.
            Canvas(Modifier.matchParentSize().padding(start = width * .09f, end = width * .055f,
                top = width * .055f, bottom = width * .055f)) {
                val gold = Color(0xFFFFDFAD).copy(.72f)
                drawRect(gold, style = androidx.compose.ui.graphics.drawscope.Stroke(size.width * .009f))
                val r = size.width * .22f
                drawCircle(gold, r, Offset(center.x, size.height * .69f))
                for (i in 0..7) {
                    val y = size.height * (.69f + .019f * i)
                    drawLine(tint, Offset(0f, y), Offset(size.width, y), size.width * .014f)
                }
            }
            if (width > 54.dp) {
                val fs = (width.value * .116f).sp
                Text(book.title, Modifier.padding(start = width * .15f, end = width * .1f, top = width * .19f)
                    .fillMaxWidth(), color = Color(0xFFFFEBD3), fontSize = fs, fontFamily = FontFamily.Serif,
                    fontWeight = bold, maxLines = 4, lineHeight = fs * 1.1, textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis)
            }
            if (book.coverUrl != null) AsyncImage(book.coverUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to Color.Black.copy(.35f), .02f to Color.White.copy(.24f),
                .046f to Color.Black.copy(.06f), .064f to Color.Black.copy(.32f),
                .078f to Color.White.copy(.17f), .12f to Color.Transparent,
                .94f to Color.Transparent, 1f to Color.Black.copy(.16f))))
        }
    }
}

fun bookTime(seconds: Int): String {
    if (seconds <= 0) return ""
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    return listOfNotNull(if (hours > 0) "$hours ч" else null,
        if (minutes > 0 || hours == 0) "${minutes.coerceAtLeast(1)} мин" else null).joinToString(" ")
}
fun timecode(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000
    val hours = sec / 3600
    return (if (hours > 0) "$hours:" else "") +
        (sec / 60 % 60).toString().padStart(2, '0') + ":" + (sec % 60).toString().padStart(2, '0')
}
fun amount(n: Int, one: String, few: String, many: String) = "$n " + when {
    n % 100 in 11..14 -> many
    n % 10 == 1 -> one
    n % 10 in 2..4 -> few
    else -> many
}
fun chapterName(track: Track, index: Int) = track.title.takeUnless { it.isBlank() || it.toIntOrNull() != null }
    ?: "Глава ${index + 1}"
