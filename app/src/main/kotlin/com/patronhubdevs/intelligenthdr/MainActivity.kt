package com.patronhubdevs.intelligenthdr

import com.patronhubdevs.intelligenthdr.ui.HdrTheme
import androidx.activity.enableEdgeToEdge
import android.content.res.Configuration
import android.os.Bundle
import androidx.annotation.StringRes
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.patronhubdevs.intelligenthdr.ui.CameraScreen
import com.patronhubdevs.intelligenthdr.ui.GalleryScreen
import com.patronhubdevs.intelligenthdr.ui.ManualScreen
import com.patronhubdevs.intelligenthdr.ui.QueueScreen
import com.patronhubdevs.intelligenthdr.ui.SettingsScreen
import com.patronhubdevs.intelligenthdr.ui.StudioScreen

private data class Destination(val route: String, @param:StringRes val label: Int, val icon: String)
private val DESTINATIONS = listOf(
    Destination("camera", R.string.nav_camera, "\uD83D\uDCF7"), Destination("studio", R.string.nav_studio, "\u2728"), Destination("gallery", R.string.nav_gallery, "\uD83D\uDDBC"),
    Destination("manual", R.string.nav_manual, "\uD83C\uDF9B"), Destination("queue", R.string.nav_queue, "\u23F3"), Destination("settings", R.string.nav_settings, "\u2699"),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()   // system-bar icon colours follow light/dark instead of vanishing on a dark background
        val container = applicationContext.container
        setContent {
            HdrTheme { AppRoot(container) }
        }
    }
}

@Composable
private fun AppRoot(c: AppContainer) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "camera"
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val go: (String) -> Unit = { r -> nav.navigate(r) { popUpTo(nav.graph.startDestinationId) { saveState = true }; launchSingleTop = true; restoreState = true } }
    Scaffold(
        bottomBar = {
            if (!landscape) NavigationBar {
                DESTINATIONS.forEach { d ->
                    NavigationBarItem(
                        selected = route == d.route,
                        onClick = { go(d.route) },
                        icon = { Text(d.icon, modifier = Modifier.clearAndSetSemantics { }) }, label = { Text(stringResource(d.label), maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall) },   // emoji is decorative; the label carries the meaning
                    )
                }
            }
        },
    ) { inner ->
      Row(Modifier.padding(inner)) {
        // Landscape: a side rail instead of the bottom bar, so the camera keeps its height.
        if (landscape) Column(Modifier.fillMaxHeight().width(80.dp).background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            DESTINATIONS.forEach { d ->
                NavigationRailItem(
                    selected = route == d.route, onClick = { go(d.route) },
                    icon = { Text(d.icon, modifier = Modifier.clearAndSetSemantics { }) },
                    label = { Text(stringResource(d.label), maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall) },
                )
            }
        }
        NavHost(nav, startDestination = "camera", modifier = Modifier.weight(1f).fillMaxHeight()) {
            composable("camera") { CameraScreen(c) }
            composable("studio") { StudioScreen(c) }
            composable("gallery") { GalleryScreen(c, onOpenStudio = { go("studio") }) }
            composable("manual") { ManualScreen(c) }
            composable("queue") { QueueScreen(c) }
            composable("settings") { SettingsScreen(c) }
        }
      }
    }
}
