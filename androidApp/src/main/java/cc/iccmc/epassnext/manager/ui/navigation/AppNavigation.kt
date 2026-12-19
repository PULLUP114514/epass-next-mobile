package cc.iccmc.epassnext.manager.ui.navigation

import androidx.activity.ComponentActivity
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import cc.iccmc.epassnext.wireless.WirelessToolPage
import cc.iccmc.epassnext.wireless.BlePicker
import cc.iccmc.epassnext.wireless.NextWireless
import cc.iccmc.epassnext.wireless.BootCapture
import cc.iccmc.epassnext.wireless.shareBootDiagnostic
import cc.iccmc.epassnext.manager.ui.screens.ImageStudio
import cc.iccmc.epassnext.manager.ui.screens.DebugToolsScreen
import cc.iccmc.epassnext.wireless.EpassSettingsPage
import cc.iccmc.epassnext.wireless.StreetPassPage
import cc.iccmc.epassnext.wireless.NetworkToolsPage
import cc.iccmc.epassnext.manager.ui.screens.HomeScreen
import cc.iccmc.epassnext.manager.ui.screens.AppsScreen
import cc.iccmc.epassnext.manager.ui.screens.DispImgScreen
import cc.iccmc.epassnext.manager.ui.screens.MaterialEditorScreen
import cc.iccmc.epassnext.manager.ui.screens.MaterialsScreen
import cc.iccmc.epassnext.manager.MainActivity
import cc.iccmc.epassnext.manager.viewmodel.DispImgViewModel
import cc.iccmc.epassnext.manager.viewmodel.MaterialEditorViewModel
import cc.iccmc.epassnext.manager.viewmodel.MaterialsViewModel

private const val PAGE_FADE_MS = 180

@Composable
fun AppNavigation() {
    val navController = rememberNavController()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val openBootCapture by MainActivity.openBootCapture.collectAsState()
    LaunchedEffect(openBootCapture) {
        if (openBootCapture) {
            navController.navigate("boot-diagnostics") { launchSingleTop = true }
            MainActivity.openBootCapture.value = false
        }
    }
    val pendingBlePair by MainActivity.pendingBlePairLink.collectAsState()
    pendingBlePair?.let { link ->
        key(link) {
            BlePicker(initialLink = link) { MainActivity.pendingBlePairLink.compareAndSet(link, null) }
        }
    }
    val report = BootCapture.shareRequest
    LaunchedEffect(report, lifecycle) {
        if (report != null) lifecycle.withResumed {
            BootCapture.shareHandled()
            try { shareBootDiagnostic(context, report) }
            catch (e: Exception) { BootCapture.shareError = e.localizedMessage ?: "无法打开分享窗格，可重试分享" }
        }
    }
    val blePeer = NextWireless.identity

    val screens = listOf(Screen.Home, Screen.DispImg, Screen.Materials, Screen.StreetPass, Screen.Apps)

    val incomingPackage by MainActivity.pendingEppk.collectAsState()
    LaunchedEffect(incomingPackage) {
        if (incomingPackage != null) navController.navigate(Screen.Apps.route) { launchSingleTop = true }
    }

    val pendingZipUri by MainActivity.pendingZipImport.collectAsState()
    LaunchedEffect(pendingZipUri) {
        if (pendingZipUri != null) {
            navController.navigate(Screen.Materials.route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
            }
        }
    }

    val activeEntry by navController.currentBackStackEntryAsState()
    val selectedRoute = when (val route = activeEntry?.destination?.route) {
        Screen.MaterialEditor.route -> Screen.Materials.route
        Screen.Materials.route, Screen.DispImg.route, Screen.StreetPass.route, Screen.Apps.route -> route
        else -> Screen.Home.route
    }
    val showNav = activeEntry?.destination?.route != "uart-terminal"
    val destination: @Composable (Screen, Modifier) -> Unit = { screen, modifier ->
        val selected = selectedRoute == screen.route
        Surface(color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.selectable(selected, role = Role.Tab) {
                if (screen == Screen.Home) {
                    navController.popBackStack(Screen.Home.route, inclusive = false)
                } else navController.navigate(screen.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }) {
            Column(Modifier.heightIn(min = 56.dp).padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(screen.icon, contentDescription = null)
                Text(screen.title, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
        val rail = showNav && maxWidth > maxHeight && maxWidth >= 520.dp
        Row {
            if (rail) Surface {
                Column(Modifier.width(72.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    screens.forEach { destination(it, Modifier.fillMaxWidth()) }
                }
            }
            Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (showNav && !rail) Row {
                        screens.forEach { destination(it, Modifier.weight(1f)) }
                    }
                }
            ) { innerPadding ->
                // 设备侧列表（素材/扩列图）的 ViewModel 挂到 Activity 上而不是各自的
                // NavBackStackEntry：底栏切页会 popUpTo(saveState)，那会 clear 掉 entry 的
                // ViewModelStore，列表每次回来都要重扫一遍设备。挂在 Activity 上后缓存能活过切页。
                val deviceListsOwner = LocalContext.current as ComponentActivity

                NavHost(
                    navController = navController,
                    startDestination = Screen.Home.route,
                    enterTransition = { fadeIn(tween(PAGE_FADE_MS)) },
                    exitTransition = { fadeOut(tween(PAGE_FADE_MS)) },
                    modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)
                ) {
                    composable(Screen.Home.route) {
                        HomeScreen(
                            onTools = { navController.navigate("debug-tools") },
                            onSettings = { navController.navigate("settings") },
                            onFiles = { navController.navigate("files") },
                            onLogo = { navController.navigate("logo") },
                            onOta = { navController.navigate("ota") },
                            onWirelessTerminal = { navController.navigate("uart-terminal") }
                        )
                    }
                    composable("debug-tools") {
                        DebugToolsScreen(
                            onBack = { navController.popBackStack() },
                            onNetwork = { navController.navigate("network") },
                            onBootCapture = {
                                NextWireless.startBootCapture(context)
                                navController.navigate("boot-diagnostics")
                            }
                        )
                    }
                    composable("settings") {
                        EpassSettingsPage(onBack = { navController.popBackStack() }, open = { navController.navigate(it) })
                    }
                    composable("network") { NetworkToolsPage { navController.popBackStack() } }
                    composable(Screen.StreetPass.route) { StreetPassPage() }
                    listOf("uart-terminal", "boot-diagnostics", "ota", "files").forEach { route ->
                        composable(route) { WirelessToolPage(route) { navController.popBackStack() } }
                    }
                    composable("logo") { ImageStudio() }
                    composable(Screen.DispImg.route) {
                        val app = LocalContext.current.applicationContext as android.app.Application
                        val dispImgViewModel: DispImgViewModel = viewModel(
                            viewModelStoreOwner = deviceListsOwner,
                            factory = DispImgViewModel.Factory(app)
                        )
                        LaunchedEffect(blePeer) {
                            dispImgViewModel.setDevice(blePeer)
                        }
                        DispImgScreen(viewModel = dispImgViewModel)
                    }

                    composable(Screen.Materials.route) { backStackEntry ->
                        val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as android.app.Application
                        val materialsViewModel: MaterialsViewModel = viewModel(
                            viewModelStoreOwner = deviceListsOwner,
                            factory = MaterialsViewModel.Factory(app)
                        )
                        val materialCreated by backStackEntry.savedStateHandle
                            .getStateFlow("materialCreated", false)
                            .collectAsState()

                        LaunchedEffect(blePeer) {
                            materialsViewModel.setDevice(blePeer)
                        }

                        LaunchedEffect(materialCreated) {
                            if (materialCreated) {
                                materialsViewModel.refreshLocal()
                                backStackEntry.savedStateHandle["materialCreated"] = false
                            }
                        }

                        // Consume pending zip import
                        val pendingUri by MainActivity.pendingZipImport.collectAsState()
                        LaunchedEffect(pendingUri) {
                            pendingUri?.let { uri ->
                                materialsViewModel.importZip(uri)
                                MainActivity.pendingZipImport.value = null
                            }
                        }

                        MaterialsScreen(
                            viewModel = materialsViewModel,
                            onCreateMaterial = {
                                navController.navigate(Screen.MaterialEditor.route) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }

                    composable(Screen.MaterialEditor.route) {
                        val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as android.app.Application
                        val editorViewModel: MaterialEditorViewModel = viewModel(
                            factory = MaterialEditorViewModel.Factory(app)
                        )
                        MaterialEditorScreen(
                            viewModel = editorViewModel,
                            onBack = { navController.popBackStack() },
                            onCreated = {
                                navController.previousBackStackEntry
                                    ?.savedStateHandle
                                    ?.set("materialCreated", true)
                                navController.popBackStack()
                            }
                        )
                    }

                    composable(Screen.Apps.route) { AppsScreen() }
                }
            }
        }
    }
}
