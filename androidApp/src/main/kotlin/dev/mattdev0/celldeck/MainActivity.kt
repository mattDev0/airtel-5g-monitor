package dev.mattdev0.celldeck

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dev.mattdev0.celldeck.ui.CellDeckApp
import dev.mattdev0.celldeck.ui.CellDeckViewModel
import dev.mattdev0.celldeck.ui.theme.CellDeckTheme

class MainActivity : ComponentActivity() {
    private val viewModel: CellDeckViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CellDeckTheme {
                CellDeckApp(viewModel = viewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.onForegroundChanged(true)
    }

    override fun onStop() {
        viewModel.onForegroundChanged(false)
        super.onStop()
    }
}
