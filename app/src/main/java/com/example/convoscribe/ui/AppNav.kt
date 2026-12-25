package com.example.convoscribe.ui

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

object Routes {
    const val LIST = "list"
    const val RECORD = "record"
    const val DETAIL = "detail/{id}"
    fun detail(id: Long) = "detail/$id"
    const val SETTINGS = "settings"
}

@Composable
fun AppNav() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = Routes.LIST) {
        composable(Routes.LIST) {
            com.example.convoscribe.ui.list.ListScreen(
                onOpen = { nav.navigate(Routes.detail(it)) },
                onRecord = { nav.navigate(Routes.RECORD) },
                onSettings = { nav.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.RECORD) {
            com.example.convoscribe.ui.record.RecordScreen(
                onClose = { nav.popBackStack() },
                onStopped = { id ->
                    nav.navigate(Routes.detail(id)) { popUpTo(Routes.RECORD) { inclusive = true } }
                },
            )
        }
        composable(
            Routes.DETAIL,
            arguments = listOf(navArgument("id") { type = NavType.LongType }),
        ) { entry ->
            com.example.convoscribe.ui.detail.DetailScreen(
                id = entry.arguments!!.getLong("id"),
                onBack = { nav.popBackStack() },
            )
        }
        composable(Routes.SETTINGS) {
            com.example.convoscribe.ui.settings.SettingsScreen(onBack = { nav.popBackStack() })
        }
    }
}

