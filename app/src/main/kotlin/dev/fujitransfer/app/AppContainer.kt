package dev.fujitransfer.app

import android.content.Context
import androidx.room.Room
import dev.fujitransfer.data.CameraMedia
import dev.fujitransfer.data.FujiTransferRepository
import dev.fujitransfer.data.db.FujiTransferDatabase
import dev.fujitransfer.data.diagnostics.RedactedDiagnostics
import dev.fujitransfer.data.media.AndroidMediaPublisher
import dev.fujitransfer.data.prefs.UserPreferencesStore
import dev.fujitransfer.data.transport.AndroidBleScanner
import dev.fujitransfer.data.transport.AndroidWifiConnector
import dev.fujitransfer.feature.FujiTransferViewModel
import java.io.File

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: FujiTransferDatabase = Room.databaseBuilder(
        appContext,
        FujiTransferDatabase::class.java,
        "fuji_transfer.db",
    ).build()

    val diagnostics = RedactedDiagnostics(appContext.cacheDir)
    val mediaCache = CameraMedia(appContext.cacheDir)
    val mediaPublisher = AndroidMediaPublisher(appContext)
    val bleScanner = AndroidBleScanner(appContext)
    val wifiConnector = AndroidWifiConnector(appContext)
    val prefsStore = UserPreferencesStore(appContext)

    val repository = FujiTransferRepository(
        db = database,
        mediaPublisher = mediaPublisher,
        mediaCache = mediaCache,
        diagnostics = diagnostics,
        partsDir = File(appContext.filesDir, "parts"),
    )

    val viewModelFactory = FujiTransferViewModel.Factory(
        repository = repository,
        bleScanner = bleScanner,
        wifiConnector = wifiConnector,
        mediaCache = mediaCache,
        diagnostics = diagnostics,
        prefsStore = prefsStore,
    )
}
