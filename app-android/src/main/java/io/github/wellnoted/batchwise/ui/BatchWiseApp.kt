package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.People
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

/** Top-level destinations shown in the bottom bar. */
enum class Destination(val route: String, val label: String, val icon: ImageVector, val blurb: String) {
    Plan("plan", "Plan", Icons.Outlined.CalendarMonth, "Your week of eating occasions."),
    Recipes("recipes", "Recipes", Icons.AutoMirrored.Outlined.MenuBook, "Your recipe library and forks."),
    Lists("lists", "Lists", Icons.AutoMirrored.Outlined.ListAlt, "Shopping lists for any date range."),
    Kitchen("kitchen", "Kitchen", Icons.Outlined.Kitchen, "Inventory, leftovers and batch cook mode."),
    People("people", "People", Icons.Outlined.People, "Household members, friends and guests."),
}

@Composable
fun BatchWiseApp() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val current = backStackEntry?.destination

    Scaffold(
        bottomBar = {
            NavigationBar {
                Destination.entries.forEach { dest ->
                    NavigationBarItem(
                        selected = current?.hierarchy?.any { it.route == dest.route } == true,
                        onClick = {
                            navController.navigate(dest.route) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(dest.icon, contentDescription = null) },
                        label = { Text(dest.label) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Destination.Plan.route,
            modifier = Modifier.padding(padding),
        ) {
            Destination.entries.forEach { dest ->
                composable(dest.route) { PlaceholderScreen(dest) }
            }
        }
    }
}
