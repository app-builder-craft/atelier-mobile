package atelier.mobile.interfaceui

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import java.util.Locale

@Composable
internal fun selecteurLangue() {
    var ouvert by remember { mutableStateOf(false) }
    val langues = BuildConfig.LANGUES_LIVREES.split(",")
    val choix = AppCompatDelegate.getApplicationLocales()[0]?.toLanguageTag()
    val selection = choix?.let { Locale.lookupTag(Locale.LanguageRange.parse(it), langues) }
    val nom = selection?.let { Locale.forLanguageTag(it) }?.let { it.getDisplayName(it) } ?: "Comme le téléphone"
    Button(onClick = { ouvert = true }) { Text("Langue : $nom") }
    if (ouvert) {
        AlertDialog(
            onDismissRequest = { ouvert = false },
            title = { Text("Langue de l’application") },
            text = {
                Column(Modifier.selectableGroup()) {
                    for (balise in listOf("") + langues) {
                        val locale = Locale.forLanguageTag(balise)
                        val active = if (balise.isEmpty()) choix == null else selection == balise
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(active, role = Role.RadioButton) {
                                ouvert = false
                                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(balise))
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = active, onClick = null)
                            if (balise.isEmpty()) {
                                Text("Comme le téléphone")
                            } else {
                                Text(locale.getDisplayName(locale), style = TextStyle(localeList = LocaleList(balise)))
                            }
                        }
                    }
                }
            },
            confirmButton = {},
        )
    }
}
