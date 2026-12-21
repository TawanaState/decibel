package dev.decibelle.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.decibelle.app.ui.DecibelleRoot

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val stateHolder = (application as DecibelleApp).stateHolder
        setContent {
            DecibelleRoot(stateHolder = stateHolder)
        }
    }
}
