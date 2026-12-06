package you.deepfuck.shortvideo

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import java.io.File
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import you.deepfuck.shortvideo.data.CatalogSyncWorker
import you.deepfuck.shortvideo.data.V1ThemeMode
import you.deepfuck.shortvideo.ui.dualtrack.DualTrackApp

/**
 * Primary launcher entry hosting the native Dual-Track (AList + TVBox) Compose client.
 * Keeps legacy MainActivity reachable from Settings for classic feeds/ASMR.
 */
class TvBoxActivity : ComponentActivity() {
    private val viewModel by viewModels<DualTrackViewModel>()
    private val pipMode = mutableStateOf(false)
    private val fullscreenMode = mutableStateOf(false)
    private var pipRequested = false
    private var pendingUpdateApk: File? = null

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    private val installPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val apk = pendingUpdateApk ?: return@registerForActivityResult
        if (packageManager.canRequestPackageInstalls()) {
            openPackageInstaller(apk)
        } else {
            viewModel.reportAppUpdateInstallError("需要允许此应用安装未知来源应用")
        }
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_PIP_TOGGLE) {
                viewModel.playback.togglePlayback()
                updatePipActions()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WorkManager.getInstance(this).cancelAllWorkByTag(CatalogSyncWorker.TAG)
        val filter = IntentFilter(ACTION_PIP_TOGGLE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(pipReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(pipReceiver, filter)
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        lifecycleScope.launch {
            viewModel.playback.snapshot
                .map { it.playWhenReady }
                .distinctUntilChanged()
                .collect { updatePipActions() }
        }
        setContent {
            val state by viewModel.state.collectAsStateWithLifecycle()
            val lightChrome = state.theme == V1ThemeMode.LIGHT && !state.playerOpen && !fullscreenMode.value
            SideEffect {
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = lightChrome
                    isAppearanceLightNavigationBars = lightChrome
                }
            }
            DualTrackApp(
                viewModel = viewModel,
                pipMode = pipMode.value,
                fullscreen = fullscreenMode.value,
                onFullscreenChanged = ::setFullscreen,
                onPipRequested = ::enterPip,
                onDownloadAppUpdate = ::downloadAppUpdate,
                onInstallAppUpdate = ::installAppUpdate,
                onOpenLegacyLibrary = {
                    viewModel.onBackgrounded()
                    startActivity(Intent(this, MainActivity::class.java))
                },
            )
        }
    }

    override fun onPause() {
        viewModel.syncCurrentPlaybackHistory(force = true)
        super.onPause()
    }

    override fun onStop() {
        if (!isInPictureInPictureMode && !pipRequested) {
            viewModel.onBackgrounded()
        }
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(pipReceiver)
        super.onDestroy()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        pipRequested = false
        pipMode.value = inPip
        updatePipActions()
    }

    private fun setFullscreen(fullscreen: Boolean) {
        fullscreenMode.value = fullscreen
        requestedOrientation = if (fullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            if (fullscreen) {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            } else {
                show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        pipRequested = true
        if (!runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)) {
            pipRequested = false
        }
    }

    private fun updatePipActions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (isInPictureInPictureMode || pipRequested) {
            runCatching { setPictureInPictureParams(pipParams()) }
        }
    }

    private fun pipParams(): PictureInPictureParams {
        val playing = viewModel.playback.snapshot.value.playWhenReady
        val toggle = PendingIntent.getBroadcast(
            this,
            1902,
            Intent(ACTION_PIP_TOGGLE).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val action = RemoteAction(
            Icon.createWithResource(
                this,
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
            ),
            if (playing) "暂停" else "播放",
            if (playing) "暂停" else "播放",
            toggle,
        )
        val size = viewModel.playback.player.videoSize
        val ratio = if (size.width > 0 && size.height > 0) {
            (size.width.toDouble() / size.height).coerceIn(0.42, 2.39)
        } else {
            16.0 / 9.0
        }
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
            .setActions(listOf(action))
            .build()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun downloadAppUpdate() {
        requestNotificationPermissionIfNeeded()
        viewModel.downloadAppUpdate()
    }

    private fun installAppUpdate(apkPath: String) {
        val updateDirectory = File(filesDir, "app-updates").canonicalFile
        val apk = runCatching { File(apkPath).canonicalFile }.getOrNull()
        if (
            apk == null ||
            apk.parentFile != updateDirectory ||
            !apk.isFile ||
            !apk.name.endsWith(".apk", ignoreCase = true)
        ) {
            viewModel.reportAppUpdateInstallError("安装包不存在，请重新下载")
            return
        }
        pendingUpdateApk = apk
        if (packageManager.canRequestPackageInstalls()) {
            openPackageInstaller(apk)
            return
        }
        val permissionIntent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:$packageName"),
        )
        runCatching { installPermission.launch(permissionIntent) }
            .onFailure {
                viewModel.reportAppUpdateInstallError("无法打开安装权限设置")
            }
    }

    private fun openPackageInstaller(apk: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newRawUri("应用更新", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(installIntent) }
            .onSuccess { pendingUpdateApk = null }
            .onFailure {
                viewModel.reportAppUpdateInstallError("无法打开系统安装器")
            }
    }

    companion object {
        private const val ACTION_PIP_TOGGLE = "you.deepfuck.shortvideo.action.TVBOX_PIP_TOGGLE"
    }
}
