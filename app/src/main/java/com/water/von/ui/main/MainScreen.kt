package com.water.von.ui.main

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.water.von.data.AppStateRepository
import com.water.von.ui.screens.MonitorScreen
import com.water.von.ui.screens.RelaySettingsScreen
import com.water.von.ui.screens.StationSettingsScreen

/**
 * 用户端主容器页面 MainScreen
 * 全屏专注监控主界面（全局竖屏锁定），右上角菜单进入工作时长、站点名称与关于弹窗
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(modifier: Modifier = Modifier) {
    var currentRoute by rememberSaveable { mutableStateOf(AppRoute.MONITOR) }
    var showMenu by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = !currentRoute.isPrimary) {
        currentRoute = AppRoute.MONITOR
    }

    val stationTitle by AppStateRepository.stationChineseName.collectAsState()

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("关于本系统", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("污水厂药液自动采样监控系统 V2.2")
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("当前站点：$stationTitle")
                    Text("技术支持：冯工")
                    Text("电话：13306400990")
                }
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) {
                    Text("确定")
                }
            }
        )
    }

    val topBarTitle = currentRoute.title ?: stationTitle

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = topBarTitle,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp
                    )
                },
                navigationIcon = {
                    if (!currentRoute.isPrimary) {
                        IconButton(onClick = { currentRoute = AppRoute.MONITOR }) {
                            Text(
                                text = "❮",
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 22.sp
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary
                ),
                actions = {
                    IconButton(onClick = { showMenu = true }) {
                        Text(
                            text = "⋮",
                            fontSize = 24.sp,
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("⏱️ 工作时长") },
                            onClick = {
                                showMenu = false
                                currentRoute = AppRoute.RELAY_SETTINGS
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("⚙️ 站点名称") },
                            onClick = {
                                showMenu = false
                                currentRoute = AppRoute.STATION_SETTINGS
                            }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("ℹ️ 关于本系统") },
                            onClick = {
                                showMenu = false
                                showAboutDialog = true
                            }
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            color = MaterialTheme.colorScheme.background
        ) {
            when (currentRoute) {
                AppRoute.MONITOR -> MonitorScreen()
                AppRoute.RELAY_SETTINGS -> RelaySettingsScreen()
                AppRoute.STATION_SETTINGS -> StationSettingsScreen()
            }
        }
    }
}
