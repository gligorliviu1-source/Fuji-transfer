package dev.fujitransfer.app.navigation

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.fujitransfer.feature.FujiTransferViewModel
import dev.fujitransfer.feature.GalleryScreen
import dev.fujitransfer.feature.HomeScreen
import dev.fujitransfer.feature.SettingsScreen
import dev.fujitransfer.feature.TransferCenterScreen
import dev.fujitransfer.feature.ViewerScreen
import java.io.File

private enum class TopTab(val route: String, val label: String) {
    HOME("home", "Home"),
    GALLERY("gallery", "Gallery"),
    TRANSFERS("transfers", "Transfers"),
    SETTINGS("settings", "Settings"),
}

@Composable
fun FujiTransferNavHost(
    viewModel: FujiTransferViewModel,
    hasBlePermissions: () -> Boolean,
    onRequestBlePermissions: () -> Unit,
    onOpenUri: (String, String) -> Unit,
    onExportDiagnostics: (File) -> Unit,
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: TopTab.HOME.route
    val showBottomBar = !currentRoute.startsWith("viewer/")
    val activeCount by viewModel.activeJobCount.collectAsState()

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    TopTab.entries.forEach { tab ->
                        val icon = when (tab) {
                            TopTab.HOME -> Icons.Default.Home
                            TopTab.GALLERY -> Icons.Default.PhotoLibrary
                            TopTab.TRANSFERS -> Icons.Default.Download
                            TopTab.SETTINGS -> Icons.Default.Settings
                        }
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                if (tab == TopTab.TRANSFERS && activeCount > 0) {
                                    BadgedBox(badge = { Badge { Text(activeCount.toString()) } }) {
                                        Icon(icon, contentDescription = tab.label)
                                    }
                                } else {
                                    Icon(icon, contentDescription = tab.label)
                                }
                            },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopTab.HOME.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(TopTab.HOME.route) {
                HomeScreen(
                    viewModel = viewModel,
                    onRequestBlePermissions = onRequestBlePermissions,
                    hasBlePermissions = hasBlePermissions,
                    onOpenGallery = { navController.navigate(TopTab.GALLERY.route) },
                )
            }
            composable(TopTab.GALLERY.route) {
                GalleryScreen(
                    viewModel = viewModel,
                    onOpenViewer = { baseName ->
                        navController.navigate("viewer/${Uri.encode(baseName)}")
                    },
                )
            }
            composable(TopTab.TRANSFERS.route) {
                TransferCenterScreen(
                    viewModel = viewModel,
                    onOpenUri = onOpenUri,
                )
            }
            composable(TopTab.SETTINGS.route) {
                SettingsScreen(
                    viewModel = viewModel,
                    onExportDiagnostics = onExportDiagnostics,
                )
            }
            composable(
                route = "viewer/{baseName}",
                arguments = listOf(navArgument("baseName") { type = NavType.StringType }),
            ) { entry ->
                val baseName = Uri.decode(entry.arguments?.getString("baseName").orEmpty())
                ViewerScreen(
                    baseName = baseName,
                    viewModel = viewModel,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
