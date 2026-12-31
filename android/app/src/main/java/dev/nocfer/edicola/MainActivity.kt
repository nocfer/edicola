package dev.nocfer.edicola

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.nocfer.edicola.ui.EdicolaTheme
import dev.nocfer.edicola.ui.Root

private const val FILTER = "todayFilter"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(FILTER)?.let { app.todayFilter.value = it }
        enableEdgeToEdge()
        setContent { EdicolaTheme { Root() } }
    }

    override fun onStart() {
        super.onStart()
        app.keepSyncing()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(FILTER, app.todayFilter.value)
    }
}
