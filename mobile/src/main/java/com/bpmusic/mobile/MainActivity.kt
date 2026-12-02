package com.bpmusic.mobile

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.bpmusic.core.SessionMode
import com.bpmusic.mobile.ui.BaselineScreen
import com.bpmusic.mobile.ui.Bpm
import com.bpmusic.mobile.ui.BpmusicTheme
import com.bpmusic.mobile.ui.DemoScreen
import com.bpmusic.mobile.ui.DiscoverScreen
import com.bpmusic.mobile.ui.HistoryScreen
import com.bpmusic.mobile.ui.HomeScreen
import com.bpmusic.mobile.ui.LibraryScreen
import com.bpmusic.mobile.ui.LivePill
import com.bpmusic.mobile.ui.OneLine
import com.bpmusic.mobile.ui.collectAsStateCompat
import com.bpmusic.mobile.ui.ambientGlow
import com.bpmusic.mobile.ui.rememberLiveHr
import com.bpmusic.mobile.ui.OnboardingScreen
import com.bpmusic.mobile.ui.SessionScreen
import com.bpmusic.mobile.ui.SpotifyScreen
import kotlinx.coroutines.launch

enum class Screen { ONBOARDING, BASELINE, HOME, SESSION, LIBRARY, SPOTIFY, DISCOVER, DEMO, HISTORY }

class MainActivity : ComponentActivity() {

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Dark bars whatever the system theme is: the app is dark only, so
        // dark icons from a light system theme would vanish against it.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        askForPermissions()
        handleSpotifyRedirect(intent)

        setContent {
            BpmusicTheme {
                val profile by App.components.profileStore.profile.collectAsState()
                var startMode by remember { mutableStateOf(SessionMode.WORKOUT) }
                var startOnSpotify by remember {
                    mutableStateOf(App.components.spotifyAuth.connected.value)
                }
                // Start on Home means start, not "open the screen that has
                // another Start button on it". The session screen begins the
                // session on arrival, once.
                var startOnArrival by remember { mutableStateOf(false) }
                var screen by remember {
                    mutableStateOf(
                        if (profile.onboardingComplete) Screen.HOME else Screen.ONBOARDING
                    )
                }

                // A real back stack, because "back always means Home" is only
                // correct from one level deep. Opening Spotify from Home and
                // then Library from the drawer should walk back the way it
                // came.
                val history = remember { mutableStateListOf<Screen>() }

                fun go(destination: Screen, replace: Boolean = false) {
                    if (destination == screen) return
                    if (!replace) {
                        history.add(screen)
                        // Nobody navigates sixteen deep on purpose; this only
                        // stops a long session from growing the list forever.
                        if (history.size > 16) history.removeAt(0)
                    }
                    screen = destination
                }

                // The first run is a guided sequence, not a place to navigate
                // around, so the drawer stays out of the way until setup is
                // done. Redoing setup later from the menu keeps it, so back
                // still works there.
                val chromeVisible = profile.onboardingComplete

                // Without this, back leaves the app from any screen, since
                // every destination is a Compose state change rather than an
                // activity. Only an empty history falls through to exiting.
                BackHandler(enabled = history.isNotEmpty() && chromeVisible) {
                    screen = history.removeAt(history.lastIndex)
                }

                AppScaffold(
                    screen = screen,
                    chromeVisible = chromeVisible,
                    onNavigate = { go(it) },
                ) {
                    when (screen) {
                        Screen.ONBOARDING -> OnboardingScreen(
                            // Setup is a sequence, so each step replaces the
                            // last rather than stacking up behind it.
                            onDone = { go(Screen.BASELINE, replace = true) },
                        )
                        Screen.BASELINE -> BaselineScreen(
                            onDone = {
                                go(
                                    if (profile.onboardingComplete) Screen.HOME
                                    else Screen.LIBRARY,
                                    replace = true,
                                )
                            },
                            onSkip = {
                                go(
                                    if (profile.onboardingComplete) Screen.HOME
                                    else Screen.LIBRARY,
                                    replace = true,
                                )
                            },
                        )
                        Screen.LIBRARY -> LibraryScreen(
                            onContinue = { go(Screen.HOME, replace = true) },
                        )
                        Screen.SPOTIFY -> SpotifyScreen(
                            onBack = { go(Screen.HOME) },
                        )
                        Screen.DISCOVER -> DiscoverScreen(
                            onDone = { go(Screen.HOME) },
                        )
                        Screen.DEMO -> DemoScreen(
                            onBack = { go(Screen.HOME) },
                        )
                        Screen.HISTORY -> HistoryScreen()
                        Screen.HOME -> HomeScreen(
                            onStart = { m, spotify ->
                                startMode = m
                                startOnSpotify = spotify
                                startOnArrival = true
                                go(Screen.SESSION)
                            },
                            onOpenLibrary = { go(Screen.LIBRARY) },
                            onOpenSpotify = { go(Screen.SPOTIFY) },
                            onOpenDiscover = { go(Screen.DISCOVER) },
                            onCalibrate = { go(Screen.BASELINE) },
                            onRedoSetup = { go(Screen.ONBOARDING) },
                        )
                        Screen.SESSION -> SessionScreen(
                            initialMode = startMode,
                            useSpotify = startOnSpotify,
                            startOnArrival = startOnArrival,
                            onArrived = { startOnArrival = false },
                            onBack = { go(Screen.HOME) },
                        )
                    }
                }
            }
        }
    }

    /**
     * The activity is singleTask, so coming back from the Spotify consent page
     * delivers the redirect here rather than starting a second copy of the app.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSpotifyRedirect(intent)
    }

    private fun handleSpotifyRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "bpmusic") return
        lifecycleScope.launch {
            val error = App.components.spotifyAuth.completeLogin(data)
            Toast.makeText(
                this@MainActivity,
                error ?: "Spotify connected",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun askForPermissions() {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            permissions += Manifest.permission.READ_MEDIA_AUDIO
            permissions += Manifest.permission.POST_NOTIFICATIONS
        } else {
            permissions += Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (Build.VERSION.SDK_INT >= 31) {
            permissions += Manifest.permission.BLUETOOTH_SCAN
            permissions += Manifest.permission.BLUETOOTH_CONNECT
        }
        requestPermissions.launch(permissions.toTypedArray())
    }
}

/**
 * The app's one piece of chrome: a top bar with a menu button, and a drawer
 * that slides in from the left with every destination in it, grouped by what
 * the user is trying to do.
 *
 * Put here rather than in each screen so there is exactly one place that knows
 * what the destinations are. Screens render their content and nothing else.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppScaffold(
    screen: Screen,
    chromeVisible: Boolean,
    onNavigate: (Screen) -> Unit,
    content: @Composable () -> Unit,
) {
    if (!chromeVisible) {
        Box(Modifier.fillMaxSize().ambientGlow().statusBarsPadding().navigationBarsPadding()) { content() }
        return
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val session by App.components.sessionEngine.state.collectAsStateCompat()
    val sessionLive = session.running || session.starting

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = Bpm.Panel,
                drawerContentColor = Bpm.Text,
            ) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Spacer(Modifier.height(28.dp))
                    Wordmark(Modifier.padding(horizontal = 28.dp))
                    Text(
                        "Music that keeps up with your heart",
                        Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = Bpm.Muted,
                    )
                    Spacer(Modifier.height(12.dp))

                    DrawerGroups.forEach { (group, items) ->
                        Text(
                            group,
                            Modifier.padding(start = 28.dp, top = 18.dp, bottom = 6.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = Bpm.Muted,
                        )
                        items.forEach { item ->
                            // The session screen only watches a running
                            // session, so it is only offered while there is
                            // one. Starting is Home's job.
                            val isSession = item.screen == Screen.SESSION
                            if (isSession && !sessionLive) return@forEach
                            NavigationDrawerItem(
                                label = {
                                    OneLine(
                                        if (isSession) "Back to session" else item.label,
                                        MaterialTheme.typography.titleSmall,
                                    )
                                },
                                icon = { Icon(item.icon, contentDescription = null) },
                                selected = item.screen == screen,
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    onNavigate(item.screen)
                                },
                                modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                                colors = NavigationDrawerItemDefaults.colors(
                                    selectedContainerColor = Bpm.PanelRaised,
                                    unselectedContainerColor = Color.Transparent,
                                    selectedIconColor = Bpm.Pulse,
                                    unselectedIconColor = Bpm.Muted,
                                    selectedTextColor = Bpm.Text,
                                    unselectedTextColor = Bpm.Text,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        },
    ) {
        Scaffold(
            modifier = Modifier.ambientGlow(),
            topBar = {
                TopAppBar(
                    title = {
                        if (screen == Screen.HOME) {
                            Wordmark()
                        } else {
                            OneLine(titleFor(screen), MaterialTheme.typography.headlineSmall)
                        }
                    },
                    actions = {
                        if (screen == Screen.HOME) {
                            LivePill(rememberLiveHr())
                            Spacer(Modifier.width(14.dp))
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Filled.Menu, contentDescription = "Open menu")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        titleContentColor = Bpm.Text,
                        navigationIconContentColor = Bpm.Text,
                    ),
                )
            },
            // Transparent, so the ambient glow behind it shows through.
            containerColor = Color.Transparent,
        ) { insets ->
            Box(Modifier.fillMaxSize().padding(insets)) { content() }
        }
    }
}

/** The name, set in the display face. The colon is the beat between heart and music. */
@Composable
private fun Wordmark(modifier: Modifier = Modifier) {
    Text(
        buildAnnotatedString {
            append("BPM")
            withStyle(SpanStyle(color = Bpm.Pulse)) { append(":") }
            append("USIC")
        },
        modifier,
        style = MaterialTheme.typography.headlineMedium,
        color = Bpm.Text,
    )
}

private class DrawerItem(val screen: Screen, val label: String, val icon: ImageVector)

private val DrawerGroups = listOf(
    "Move" to listOf(
        DrawerItem(Screen.HOME, "Home", Icons.Filled.Home),
        DrawerItem(Screen.SESSION, "Live session", Icons.Filled.Favorite),
        DrawerItem(Screen.DEMO, "Demo mode", Icons.Filled.Tune),
        DrawerItem(Screen.HISTORY, "History", Icons.Filled.History),
    ),
    "Music" to listOf(
        DrawerItem(Screen.DISCOVER, "Build playlists", Icons.Filled.QueueMusic),
        DrawerItem(Screen.SPOTIFY, "Spotify", Icons.Filled.Headset),
        DrawerItem(Screen.LIBRARY, "Files on this phone", Icons.Filled.LibraryMusic),
    ),
    "You" to listOf(
        DrawerItem(Screen.BASELINE, "Resting heart rate", Icons.Filled.Timer),
        DrawerItem(Screen.ONBOARDING, "Health check", Icons.Filled.Settings),
    ),
)

private fun titleFor(screen: Screen): String = when (screen) {
    Screen.HOME -> "BPM:USIC"
    Screen.SESSION -> "Live session"
    Screen.LIBRARY -> "Files"
    Screen.SPOTIFY -> "Spotify"
    Screen.DISCOVER -> "Playlists"
    Screen.DEMO -> "Demo mode"
    Screen.HISTORY -> "History"
    Screen.BASELINE -> "Resting heart rate"
    Screen.ONBOARDING -> "Setup"
}
