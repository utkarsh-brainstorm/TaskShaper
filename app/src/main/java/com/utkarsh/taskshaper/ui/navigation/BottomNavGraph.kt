package com.utkarsh.taskshaper.ui.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.utkarsh.taskshaper.TaskShaperApp
import com.utkarsh.taskshaper.ui.screens.calendar.CalendarScreen
import com.utkarsh.taskshaper.ui.screens.calendar.CalendarViewModel
import com.utkarsh.taskshaper.ui.screens.insights.InsightsScreen
import com.utkarsh.taskshaper.ui.screens.insights.InsightsViewModel
import com.utkarsh.taskshaper.ui.screens.settings.SettingsScreen
import com.utkarsh.taskshaper.ui.screens.settings.SettingsViewModel
import com.utkarsh.taskshaper.ui.screens.today.TodayScreen
import com.utkarsh.taskshaper.ui.screens.today.TodayViewModel
import com.utkarsh.taskshaper.ui.theme.BadRed
import com.utkarsh.taskshaper.ui.theme.GoodGreen
import com.utkarsh.taskshaper.ui.theme.SquircleFloatingBar
import com.utkarsh.taskshaper.ui.theme.SquircleLarge
import com.utkarsh.taskshaper.ui.theme.SquircleMedium

@Composable
fun MainAppContainer() {
    val navController = rememberNavController()
    val syncManager = remember { TaskShaperApp.instance.wifiSyncManager }
    val syncRuntime by syncManager.state.collectAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // NavHost takes full screen so content flows continuously behind the floating dock
        NavHost(
            navController = navController,
            startDestination = Screen.Today.route,
            modifier = Modifier.fillMaxSize()
        ) {
            composable(Screen.Today.route) {
                val vm: TodayViewModel = viewModel()
                TodayScreen(viewModel = vm)
            }
            composable(Screen.Calendar.route) {
                val vm: CalendarViewModel = viewModel()
                CalendarScreen(viewModel = vm)
            }
            composable(Screen.Insights.route) {
                val vm: InsightsViewModel = viewModel()
                InsightsScreen(viewModel = vm)
            }
            composable(Screen.Settings.route) {
                val vm: SettingsViewModel = viewModel()
                SettingsScreen(viewModel = vm)
            }
        }

        // Floating navigation bar container with smooth bottom gradient fade
        // Anchored at bottom; with adjustPan it stays below keyboard while typing
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            // Gradient backdrop: starts dark at the bottom edge of the screen and becomes transparent
            // as it reaches the height of the navigation bar
            val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
            val scrimBaseColor = if (isDark) Color(0xFF000000) else MaterialTheme.colorScheme.background

            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                scrimBaseColor.copy(alpha = 0.20f),
                                scrimBaseColor.copy(alpha = 0.60f),
                                scrimBaseColor.copy(alpha = 0.88f),
                                scrimBaseColor
                            )
                        )
                    )
            )

            FloatingBottomNavBar(
                navController = navController,
                modifier = Modifier.padding(top = 16.dp)
            )
        }

        // Global Wi-Fi P2P Pairing Confirmation Dialog (SAS 6-digit authentication)
        syncRuntime.pendingPairing?.let { pairing ->
            AlertDialog(
                onDismissRequest = { syncManager.rejectPendingPairing() },
                shape = SquircleLarge,
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                title = {
                    Text(
                        text = if (pairing.isIncoming) "🔗 Allow Device Pairing?" else "🔐 Verify Pairing Code",
                        style = MaterialTheme.typography.titleMedium
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = pairing.statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SquircleMedium)
                                .background(MaterialTheme.colorScheme.surface)
                                .border(1.dp, GoodGreen.copy(alpha = 0.5f), SquircleMedium)
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = pairing.sasCode.chunked(3).joinToString(" "),
                                style = MaterialTheme.typography.headlineMedium,
                                color = GoodGreen
                            )
                        }
                        Text(
                            text = "Device: ${pairing.peerName} (${pairing.host})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { syncManager.approvePendingPairing() },
                        shape = SquircleMedium
                    ) {
                        Text("Allow & Pair")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { syncManager.rejectPendingPairing() }) {
                        Text("Reject", color = BadRed)
                    }
                }
            )
        }
    }
}

/**
 * Floating Rounded Rectangle Navigation Bar following Apple's continuous curvature (Squircle) equation.
 * Sleek icon-only dock with strictly uniform squared containers, consistent margins on all adjacent sides,
 * clean squircle border, and a translucent frosted surface flowing over the bottom gradient.
 */
@Composable
fun FloatingBottomNavBar(
    navController: NavHostController,
    modifier: Modifier = Modifier
) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 32.dp, end = 32.dp, bottom = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = SquircleFloatingBar,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val navItems = remember {
                    listOf(Screen.Today, Screen.Calendar, Screen.Insights, Screen.Settings)
                }
                navItems.forEach { screen ->
                    val isSelected = currentRoute == screen.route

                    // Addictive, smooth spring-based animations for tab selection
                    val animatedPillColor by animateColorAsState(
                        targetValue = if (isSelected) MaterialTheme.colorScheme.surface else Color.Transparent,
                        animationSpec = tween(durationMillis = 200),
                        label = "navPillColor"
                    )
                    val animatedBorderColor by animateColorAsState(
                        targetValue = if (isSelected) MaterialTheme.colorScheme.outline else Color.Transparent,
                        animationSpec = tween(durationMillis = 200),
                        label = "navBorderColor"
                    )
                    val animatedIconScale by animateFloatAsState(
                        targetValue = if (isSelected) 1.18f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        ),
                        label = "navIconScale"
                    )
                    val animatedItemColor by animateColorAsState(
                        targetValue = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        animationSpec = tween(durationMillis = 180),
                        label = "navItemColor"
                    )

                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        // Strictly uniform squared container for the icon with consistent margins
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(SquircleMedium)
                                .background(animatedPillColor)
                                .border(
                                    width = if (isSelected) 1.dp else 0.dp,
                                    color = animatedBorderColor,
                                    shape = SquircleMedium
                                )
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    if (currentRoute != screen.route) {
                                        navController.navigate(screen.route) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = screen.icon,
                                contentDescription = screen.title,
                                tint = animatedItemColor,
                                modifier = Modifier
                                    .size(24.dp)
                                    .graphicsLayer {
                                        scaleX = animatedIconScale
                                        scaleY = animatedIconScale
                                    }
                            )
                        }
                    }
                }
            }
        }
    }
}
