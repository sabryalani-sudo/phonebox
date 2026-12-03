package app.lumen.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

@Composable
fun AppBackHandler(enabled: Boolean = true, onBack: () -> Unit) = BackHandler(enabled, onBack)
