package app.abooks

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private const val HOST = "https://abooks-android-updates.vercel.app"
internal data class Release(val code: Int, val name: String, val size: Long, val sha: String) {
    val filename get() = "ABooks-$code.apk"

    companion object {
        fun newer(json: String, installed: Int): Release? {
            val data = JSONObject(json)
            val code = data.getInt("versionCode")
            if (code <= installed) return null
            return Release(code, data.getString("versionName"), data.getLong("size"),
                data.getString("sha256")).also {
                require(it.name.matches(Regex("[0-9.]{1,20}")))
                require(it.size in 1..150_000_000L && it.sha.matches(Regex("[a-f0-9]{64}")))
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun PackageInfo.signers() = if (Build.VERSION.SDK_INT >= 28) {
    signingInfo?.apkContentsSigners?.toSet()
} else signatures?.toSet()

@Suppress("DEPRECATION")
private fun verifyPackage(context: Context, apk: File, release: Release) {
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
    val pm = context.packageManager
    val installed = pm.getPackageInfo(context.packageName, flags)
    val archive = requireNotNull(pm.getPackageArchiveInfo(apk.path, flags))
    val code = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
    require(archive.packageName == installed.packageName && code == release.code.toLong())
    require(!installed.signers().isNullOrEmpty() && installed.signers() == archive.signers())
}

internal fun copyRelease(input: java.io.InputStream, apk: File, release: Release, progress: (Int) -> Unit) {
    val digest = MessageDigest.getInstance("SHA-256")
    var written = 0L
    apk.outputStream().use { output ->
        val buffer = ByteArray(65536)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            written += n
            require(written <= release.size)
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
            progress((100 * written / release.size).toInt())
        }
    }
    require(written == release.size && digest.digest().joinToString("") { "%02x".format(it) } == release.sha)
}

class UpdateModel : ViewModel() {
    private val client = OkHttpClient.Builder().followRedirects(false)
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    internal var release by mutableStateOf<Release?>(null)
        private set
    var progress by mutableIntStateOf(-1)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var ready by mutableStateOf<File?>(null)
        private set
    private var checking = false
    private var lastCheck = -60000L
    private var task: Job? = null

    fun check(context: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (checking || release != null || now - lastCheck < 60000) return
        val dir = File(context.cacheDir, "updates")
        lastCheck = now
        checking = true
        viewModelScope.launch {
            try {
                release = withContext(Dispatchers.IO) {
                    dir.listFiles()?.forEach { it.delete() }
                    val request = Request.Builder().url("$HOST/latest.json").header("Cache-Control", "no-cache").build()
                    client.newCall(request).apply { timeout().timeout(10, TimeUnit.SECONDS) }.execute().use {
                        if (it.code != 200) return@withContext null
                        Release.newer(it.peekBody(8192).string(), BuildConfig.VERSION_CODE)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed check must never interfere with offline listening.
            } finally {
                checking = false
            }
        }
    }

    fun download(context: Context) {
        val version = release ?: return
        val app = context.applicationContext
        if (progress >= 0) return
        progress = 0
        error = null
        task = viewModelScope.launch {
            val file = File(app.cacheDir, "updates/${version.filename}")
            try {
                withContext(Dispatchers.IO) {
                    file.parentFile!!.mkdirs()
                    val request = Request.Builder().url("$HOST/${version.filename}").build()
                    client.newCall(request).execute().use { response ->
                        require(response.code == 200)
                        copyRelease(requireNotNull(response.body).byteStream(), file, version) {
                            ensureActive()
                            progress = it
                        }
                    }
                    verifyPackage(app, file, version)
                }
                ready = file
            } catch (e: CancellationException) {
                file.delete()
                throw e
            } catch (_: Exception) {
                file.delete()
                error = "Не удалось скачать или проверить обновление. Попробуйте ещё раз."
            } finally {
                progress = -1
            }
        }
    }

    fun dismiss() {
        task?.cancel()
        client.dispatcher.cancelAll()
        release = null
        ready = null
        error = null
    }

    fun failed(message: String) {
        ready = null
        error = message
    }

    override fun onCleared() { client.dispatcher.cancelAll() }
}

@Composable
fun UpdateDialog(model: UpdateModel) {
    val release = model.release ?: return
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var inSettings by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        inSettings = false
        if (!context.packageManager.canRequestPackageInstalls()) {
            model.failed("Для обновления разрешите установку приложений из ABooks.")
        }
    }
    val file = model.ready
    LaunchedEffect(file, lifecycle, inSettings) {
        if (file == null || lifecycle != Lifecycle.State.RESUMED || inSettings) return@LaunchedEffect
        try {
            if (!context.packageManager.canRequestPackageInstalls()) {
                inSettings = true
                permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")))
            } else {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
                context.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                model.dismiss()
            }
        } catch (_: Exception) {
            inSettings = false
            model.failed("Не удалось открыть установщик Android.")
        }
    }
    AlertDialog(
        onDismissRequest = model::dismiss,
        title = { Text("Доступна ABooks ${release.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (model.progress >= 0) {
                    Text("Загрузка · ${model.progress}%")
                    LinearProgressIndicator({ model.progress / 100f }, Modifier.fillMaxWidth())
                } else {
                    Text(model.error ?: "Скачать обновление (${release.size / 1_000_000} МБ)? Библиотека и закладки сохранятся.")
                }
            }
        },
        confirmButton = {
            if (model.progress < 0 && file == null) {
                Button({ model.download(context) }) { Text("Обновить") }
            }
        },
        dismissButton = { TextButton(model::dismiss) { Text(if (model.progress < 0) "Позже" else "Отменить") } }
    )
}
