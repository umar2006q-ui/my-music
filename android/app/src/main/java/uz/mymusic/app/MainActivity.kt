package uz.mymusic.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uz.mymusic.app.data.Look
import uz.mymusic.app.data.Track
import uz.mymusic.app.ui.AppViewModel
import uz.mymusic.app.ui.Base
import uz.mymusic.app.ui.Bright
import uz.mymusic.app.ui.DownloadsScreen
import uz.mymusic.app.ui.DuplicatesScreen
import uz.mymusic.app.ui.HomeScreen
import uz.mymusic.app.ui.Ink
import uz.mymusic.app.ui.InputDialog
import uz.mymusic.app.ui.LibraryScreen
import uz.mymusic.app.ui.Lime
import uz.mymusic.app.ui.LocalCoverEpoch
import uz.mymusic.app.ui.MiniPlayer
import uz.mymusic.app.ui.MyMusicTheme
import uz.mymusic.app.ui.NamesScreen
import uz.mymusic.app.ui.NowPlaying
import uz.mymusic.app.ui.Raised
import uz.mymusic.app.ui.SearchScreen
import uz.mymusic.app.ui.SelectionBar
import uz.mymusic.app.ui.SettingsScreen
import uz.mymusic.app.ui.Shell
import uz.mymusic.app.ui.StatsScreen
import uz.mymusic.app.ui.TrackListScreen
import uz.mymusic.app.ui.TrackMenu

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            val options by vm.options.collectAsStateWithLifecycle()
            SideEffect {
                val light = options.look == Look.LIGHT
                WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
            }
            MyMusicTheme(options) { AppUi(vm) }
        }
        if (savedInstanceState == null) vm.shortcut(intent.action)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.player.connect()
                vm.checkUpdate()
                while (true) { // while the app is open new music should not wait for the 15-minute job
                    if (!vm.syncing.value) vm.sync()
                    delay(120_000)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        vm.shortcut(intent.action)
    }
}

private val Tabs = listOf(
    Triple("home", "Asosiy", Icons.Rounded.Home), Triple("library", "Kutubxona", Icons.Rounded.LibraryMusic),
    Triple("search", "Qidiruv", Icons.Rounded.Search), Triple("downloads", "Yuklashlar", Icons.Rounded.Download),
    Triple("settings", "Sozlamalar", Icons.Rounded.Settings),
)

@Composable
fun AppUi(vm: AppViewModel) {
    val nav = rememberNavController()
    val player by vm.player.state.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf<Track?>(null) }
    var naming by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    val coverEpoch by vm.coverEpoch.collectAsStateWithLifecycle()
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(message) {
        message?.let { vm.message.value = null; snackbar.showSnackbar(it) }
    }
    val shell = Shell(vm, PaddingValues(bottom = if (player.current != null) 210.dp else 130.dp), { menu = it }, nav::open, selected) { selected = it }
    val options by vm.options.collectAsStateWithLifecycle()
    val strength = when (options.look) { Look.DARK -> 1f; Look.LIGHT -> 0.45f; Look.BLACK -> 0f }

    CompositionLocalProvider(LocalCoverEpoch provides coverEpoch) { Surface(Modifier.fillMaxSize(), color = Base) {
        Box(Modifier.background(Brush.radialGradient(listOf(Color(0xFFC0508F).copy(alpha = 0.6f * strength), Color(0xFF3A2A7A).copy(alpha = 0.33f * strength), Color.Transparent), Offset.Zero, 900f))) {
            NavHost(nav, "home", Modifier.fillMaxSize().statusBarsPadding()) {
                composable("home") { HomeScreen(shell) }
                composable("library") { LibraryScreen(shell) { naming = true } }
                composable("search") { SearchScreen(shell) }
                composable("downloads") { DownloadsScreen(shell) }
                composable("settings") { SettingsScreen(shell) }
                composable("stats") { StatsScreen(shell) { nav.popBackStack() } }
                composable("duplicates") { DuplicatesScreen(shell) { nav.popBackStack() } }
                composable("names") { NamesScreen(shell) { nav.popBackStack() } }
                composable("list/{kind}/{key}") {
                    val args = it.arguments!!
                    TrackListScreen(shell, args.getString("kind")!!, args.getString("key")!!) { nav.popBackStack() }
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Base))).navigationBarsPadding().padding(bottom = 12.dp),
                Arrangement.spacedBy(10.dp),
            ) {
                SnackbarHost(snackbar)
                if (selected.isEmpty()) {
                    MiniPlayer(vm) { playerOpen = true }
                    NavBar(nav)
                } else SelectionBar(vm, selected) { selected = emptySet() }
            }
            AnimatedVisibility(playerOpen && player.current != null, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
                BackHandler { playerOpen = false }
                NowPlaying(vm) { playerOpen = false }
            }
        }
    } }
    menu?.let { TrackMenu(vm, it) { menu = null } }
    if (naming) InputDialog("Yangi playlist", listOf("Nomi" to ""), { naming = false }) { vm.createPlaylist(it[0]); naming = false }
}

private fun NavHostController.open(route: String) = navigate(route) {
    if (Tabs.any { it.first == route }) {
        popUpTo("home") { saveState = true }
        restoreState = true
    }
    launchSingleTop = true
}

@Composable
private fun NavBar(nav: NavHostController) {
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    Row(
        Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(68.dp).clip(CircleShape).background(Raised).padding(6.dp),
        Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        Tabs.forEach { (id, label, icon) ->
            val on = route == id
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(if (on) Lime else Color.Transparent)
                    .selectable(on, role = Role.Tab) { nav.open(id) },
                Alignment.Center,
            ) { Icon(icon, label, tint = if (on) Ink else Bright) }
        }
    }
}
