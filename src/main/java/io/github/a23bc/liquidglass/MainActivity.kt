package io.github.a23bc.liquidglass

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/**
 * The module's standalone control surface: our own process, our own view tree.
 * Nothing here touches the hook path — the glass materials are previewed and
 * demoed freely, which is exactly what injecting into a host forbids.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LiquidGlassApp()
        }
    }
}
