package dev.underdot.pocketmemory

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.underdot.pocketmemory.ui.PocketApp
import dev.underdot.pocketmemory.ui.theme.PocketTheme

class MainActivity : ComponentActivity() {
    /** Set by a notification tap. The app opens that tab once and clears it. */
    private var requestedRoute by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestedRoute = intent?.getStringExtra(EXTRA_ROUTE)
        setContent {
            PocketTheme {
                PocketApp(openRoute = requestedRoute, onRouteOpened = { requestedRoute = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedRoute = intent.getStringExtra(EXTRA_ROUTE)
    }

    companion object {
        const val EXTRA_ROUTE = "route"
    }
}
