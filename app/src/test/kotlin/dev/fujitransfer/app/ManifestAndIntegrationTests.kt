package dev.fujitransfer.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ManifestAndIntegrationTests {
    @Test
    fun `manifest declares location-free BLE and connectedDevice foreground service`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkg = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES,
        )
        val permissions = pkg.requestedPermissions?.toSet().orEmpty()
        assertTrue(Manifest.permission.BLUETOOTH_SCAN in permissions)
        assertTrue(Manifest.permission.BLUETOOTH_CONNECT in permissions)
        assertTrue(Manifest.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE in permissions)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION !in permissions)

        val fgs = pkg.services?.firstOrNull { it.name.endsWith("FujiTransferForegroundService") }
        assertTrue(fgs != null)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            fgs.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
    }

    @Test
    fun `file provider serves redacted diagnostics directory`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val diagDir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        val log = File(diagDir, "session-diagnostics.jsonl").apply { writeText("{}\n") }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", log)
        assertTrue(uri.toString().contains("session-diagnostics.jsonl"))
    }
}
