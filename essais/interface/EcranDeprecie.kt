package atelier.mobile.interfaceui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable

@Composable
internal fun ecranDeprecie() {
    OutlinedTextField(
        state = rememberTextFieldState(),
        keyboardOptions = KeyboardOptions(autoCorrect = true)
    )
}
