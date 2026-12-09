package dev.fujitransfer.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.fujitransfer.app.integration.UsbCameraManager
import dev.fujitransfer.app.navigation.FujiTransferNavHost
import dev.fujitransfer.app.service.FujiTransferForegroundService
import dev.fujitransfer.core.protocol.ptp.MediaKind
import dev.fujitransfer.data.ConnectionState
import dev.fujitransfer.feature.FujiTransferTheme
import dev.fujitransfer.feature.FujiTransferViewModel
import java.io.File
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var usbManager: UsbCameraManager
    private lateinit var viewModel: FujiTransferViewModel

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* Permissions reflected on next scan check */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as FujiTransferApplication).container
        viewModel = ViewModelProvider(this, container.viewModelFactory)[FujiTransferViewModel::class.java]
        usbManager = UsbCameraManager(this, container.repository, container.diagnostics)
        usbManager.register()
        usbManager.onIntent(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.repository.connectionState.collect { state ->
                    if (state is ConnectionState.Connecting || state is ConnectionState.Ready) {
                        FujiTransferForegroundService.ensureStarted(this@MainActivity)
                    }
                }
            }
        }

        requestNotificationPermissionIfNeeded()

        setContent {
            val prefs by viewModel.preferences.collectAsState()
            FujiTransferTheme(
                themeMode = prefs.themeMode,
                dynamicColor = prefs.dynamicColor,
            ) {
                FujiTransferNavHost(
                    viewModel = viewModel,
                    hasBlePermissions = ::hasBlePermissions,
                    onRequestBlePermissions = ::requestBlePermissions,
                    onOpenUri = ::openPublishedMedia,
                    onExportDiagnostics = ::shareDiagnosticsFile,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        usbManager.onIntent(intent)
    }

    override fun onDestroy() {
        usbManager.unregister()
        super.onDestroy()
    }

    private fun hasBlePermissions(): Boolean {
        val scan = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
        val connect = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        return scan && connect
    }

    private fun requestBlePermissions() {
        val perms = buildList {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
        permissionLauncher.launch(perms)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    private fun openPublishedMedia(uriString: String, mediaKindName: String) {
        val kind = runCatching { MediaKind.valueOf(mediaKindName) }.getOrNull()
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uriString), kind?.mimeType ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }
    }

    private fun shareDiagnosticsFile(file: File) {
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            file.writeText("")
        }
        val uri = FileProvider.getUriForFile(this, "${packageName}.diagnostics", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/x-ndjson"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(intent, "Export Redacted Diagnostics")) }
    }
}
