package atelier.mobile.interfaceui

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned

fun Modifier.ecran(nom: () -> String): Modifier {
    if (!BuildConfig.DEBUG) return this
    return onGloballyPositioned { position ->
        if (!position.boundsInWindow().isEmpty) {
            check(nom().isNotBlank()) { "L’écran doit avoir un nom." }
        }
    }
}
