package com.example.convoscribe

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.example.convoscribe.data.runStartup
import com.example.convoscribe.ui.AppNav
import com.example.convoscribe.ui.theme.ConvoScribeTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch { runStartup(this@MainActivity) }
        setContent { ConvoScribeTheme { AppNav() } }
    }
}
