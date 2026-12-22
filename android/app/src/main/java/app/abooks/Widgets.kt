package app.abooks

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.widget.RemoteViews
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Scale
import coil.transform.RoundedCornersTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MiniWidget : BookWidget()
class WideWidget : BookWidget()
class SquareWidget : BookWidget()

abstract class BookWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        redraw(context)

    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, id: Int, options: Bundle
    ) = redraw(context)

    private fun redraw(context: Context) {
        val pending = goAsync()
        Widgets.update(context).invokeOnCompletion { pending?.finish() }
    }
}

class ToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Playback.toggle()
    }
}

object Widgets {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null
    private var cached: Pair<String, Bitmap>? = null

    fun update(context: Context): Job {
        val app = context.applicationContext
        running?.cancel()
        return scope.launch {
            try {
                val manager = AppWidgetManager.getInstance(app) ?: return@launch
                fun ids(provider: Class<*>) = manager.getAppWidgetIds(ComponentName(app, provider))
                val mini = ids(MiniWidget::class.java)
                val wide = ids(WideWidget::class.java)
                val square = ids(SquareWidget::class.java)
                if (mini.isEmpty() && wide.isEmpty() && square.isEmpty()) return@launch

                val player = Playback.state.value
                val panel = Panel(app, player, Shelf.theme.value)
                fun draw(cover: Bitmap?) {
                    if (square.isNotEmpty()) {
                        manager.updateAppWidget(square, panel.render(R.layout.widget_square, cover))
                    }
                    if (mini.isEmpty() && wide.isEmpty()) return
                    val small = panel.render(R.layout.widget_mini, cover)
                    val large = panel.render(R.layout.widget_wide, cover)
                    if (Build.VERSION.SDK_INT >= 31) {
                        val layouts = mapOf(SizeF(100f, 40f) to small, SizeF(212f, 40f) to large)
                        manager.updateAppWidget(mini + wide, RemoteViews(layouts))
                    } else {
                        for (id in mini + wide) {
                            val options = manager.getAppWidgetOptions(id)
                            fun view(width: String): RemoteViews {
                                val dp = options.getInt(width, if (id in mini) 110 else 250)
                                return if (dp >= 212) large else small
                            }
                            manager.updateAppWidget(id, RemoteViews(
                                view(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH),
                                view(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                            ))
                        }
                    }
                }

                // Clicks and playback state are available even if the image is not cached.
                val url = player.book?.coverUrl
                val bitmap = cached?.takeIf { it.first == url }?.second
                draw(bitmap)
                if (url.isNullOrBlank() || bitmap != null) return@launch
                val request = ImageRequest.Builder(app).data(url).size(272, 272)
                    .allowHardware(false).scale(Scale.FILL)
                    .transformations(RoundedCornersTransformation(48f)).build()
                val result = withTimeoutOrNull(4500) { app.imageLoader.execute(request) }
                if (result is SuccessResult) {
                    val cover = result.drawable.toBitmap(272, 272)
                    cached = url to cover
                    draw(cover)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                // A launcher can remove the widget while the artwork is loading.
                Log.w("ABooks", "Не удалось обновить виджет", e)
            }
        }.also { running = it }
    }
}

private class Panel(private val app: Context, player: Playing, theme: String) {
    private val book = player.book
    private val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    private val open = PendingIntent.getActivity(app, 1, Intent(app, MainActivity::class.java).apply {
        if (book != null) action = "app.abooks.PLAYER"
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }, flags)
    private val toggle = if (book == null) open else PendingIntent.getBroadcast(
        app, 2, Intent(app, ToggleReceiver::class.java), flags
    )
    private fun openCollection(action: String, requestCode: Int) = PendingIntent.getActivity(
        app, requestCode, Intent(app, MainActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags
    )
    private val description = when {
        book == null -> R.string.widget_empty
        player.playing -> R.string.widget_pause
        else -> R.string.widget_play
    }
    private val icon = if (player.playing) R.drawable.widget_pause else R.drawable.widget_play
    private val surface = when (theme) {
        "light" -> R.drawable.widget_surface_day
        "dark" -> R.drawable.widget_surface_night
        else -> R.drawable.widget_surface
    }

    // RemoteViews normally resolves resources in the launcher's theme. Override only
    // the small action glyph and text when the user has pinned an in-app theme.
    private val overrideContext = if (theme == "system") null else {
        val mode = if (theme == "dark") Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        })
    }
    private val customButton = overrideContext?.getDrawable(icon)?.toBitmap(160, 160)

    fun render(layout: Int, bitmap: Bitmap?) = RemoteViews(app.packageName, layout).apply {
        setInt(android.R.id.background, "setBackgroundResource", surface)
        setOnClickPendingIntent(android.R.id.background, open)
        setOnClickPendingIntent(R.id.widget_toggle, toggle)
        setContentDescription(R.id.widget_toggle, app.getString(description))
        if (customButton != null) setImageViewBitmap(R.id.widget_toggle, customButton)
        else setImageViewResource(R.id.widget_toggle, icon)
        if (bitmap == null) setImageViewResource(R.id.widget_cover, R.drawable.widget_cover)
        else setImageViewBitmap(R.id.widget_cover, bitmap)
        if (layout == R.layout.widget_square) {
            setInt(R.id.widget_toggle, "setBackgroundResource", surface)
        }
        val empty = app.getString(R.string.widget_empty)
        if (layout == R.layout.widget_wide) {
            setTextViewText(R.id.widget_title, book?.title ?: app.getString(R.string.widget_app))
            setTextViewText(R.id.widget_author, book?.let {
                it.author.ifBlank { it.narrator }
            } ?: empty)
            setOnClickPendingIntent(R.id.widget_title,
                if (book != null) openCollection("app.abooks.SERIES", 3) else open)
            setOnClickPendingIntent(R.id.widget_author,
                if (!book?.author.isNullOrBlank()) openCollection("app.abooks.AUTHOR", 4) else open)
            for (id in listOf(R.id.widget_title, R.id.widget_author)) {
                if (Build.VERSION.SDK_INT >= 31 && overrideContext == null) {
                    setColor(id, "setTextColor", R.color.widget_text)
                } else setTextColor(id, (overrideContext ?: app).getColor(R.color.widget_text))
            }
        } else {
            setContentDescription(R.id.widget_cover, book?.let { "${it.title} · ${it.author}" } ?: empty)
        }
    }
}
