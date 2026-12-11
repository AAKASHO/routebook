package com.avathon.routebook.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.avathon.routebook.RouteBookApp
import com.avathon.routebook.ui.detail.StopDetailScreen
import com.avathon.routebook.ui.list.StopsListScreen
import com.avathon.routebook.ui.theme.RouteBookTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as RouteBookApp).container

        setContent {
            RouteBookTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val nav = rememberNavController()
                    NavHost(navController = nav, startDestination = "stops") {
                        composable("stops") {
                            StopsListScreen(
                                container = container,
                                onStopClick = { id -> nav.navigate("stop/$id") },
                            )
                        }
                        composable("stop/{stopId}") { backStackEntry ->
                            val stopId = backStackEntry.arguments?.getString("stopId").orEmpty()
                            StopDetailScreen(
                                container = container,
                                stopId = stopId,
                                onBack = { nav.popBackStack() },
                            )
                        }
                    }
                }
            }
        }
    }
}
