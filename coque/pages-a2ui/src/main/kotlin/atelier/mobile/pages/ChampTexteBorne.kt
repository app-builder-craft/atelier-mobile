package atelier.mobile.pages

import androidx.a2ui.compose.runtime.A2uiComponentScope
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1
import androidx.compose.material3.a2ui.catalog.MaterialA2uiBasicCatalogV1Defaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** Conserve le champ officiel et borne la valeur vers le modèle A2UI. */
internal object ChampTexteBorne : A2uiBasicCatalogV1.TextField {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        label: String,
        value: String?,
        variant: A2uiBasicCatalogV1.TextField.Variant,
        validationRegexp: String?,
        onValueChange: (String) -> Unit,
        enabled: Boolean,
        accessibility: A2uiBasicCatalogV1.AccessibilityAttributes?,
        checks: List<A2uiBasicCatalogV1.CheckRule>,
        modifier: Modifier
    ) {
        // Le modèle A2UI est mis à jour séparément de la saisie remise au clavier.
        var saisie by remember { mutableStateOf<String?>(null) }
        with(MaterialA2uiBasicCatalogV1Defaults.textField) {
            TypedContent(
                label, saisie ?: value, variant, null,
                {
                    val bornee = it.take(MAX_TEXTE)
                    saisie = bornee
                    onValueChange(bornee)
                },
                enabled, accessibility, checks, modifier
            )
        }
    }
}
