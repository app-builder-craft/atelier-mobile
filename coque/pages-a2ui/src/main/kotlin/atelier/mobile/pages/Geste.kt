package atelier.mobile.pages

import androidx.a2ui.compose.runtime.A2uiComponentProperties
import androidx.a2ui.compose.runtime.A2uiComponentScope
import androidx.a2ui.compose.runtime.A2uiProperty
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1.Button.Companion.AccessibilityProperty
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1.Button.Companion.ActionProperty
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1.Button.Companion.ChecksProperty
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1.Button.Companion.ChildProperty
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1.Button.Companion.VariantProperty
import androidx.compose.material3.a2ui.catalog.MaterialA2uiBasicCatalogV1Defaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Suppress("UNCHECKED_CAST")
internal fun Map<*, *>.contexte(): Map<String, Any?> =
    ((get("event") as? Map<*, *>)?.get("context") as? Map<String, Any?>).orEmpty()

private val bouton = MaterialA2uiBasicCatalogV1Defaults.button
private val actionLiee = A2uiProperty.dynamicAny("action")

// Alpha03 évalue les actions à la racine. Pour une liaison relative, le même
// bind officiel dans la ligne fournit le contexte avant le geste.
internal object BoutonDansLaLigne : A2uiBasicCatalogV1.Button by bouton {
    @Composable
    override fun A2uiComponentScope.Content(
        properties: A2uiComponentProperties,
        modifier: Modifier
    ) {
        val action = properties[ActionProperty] ?: return
        val contexte = action.contexte()
        if (contexte.values.none { liaison(it)?.startsWith("/") == false }) {
            with(bouton) { Content(properties, modifier) }
            return
        }

        if (contexte.values.any { it is Map<*, *> && liaison(it) == null }) return
        @Suppress("UNCHECKED_CAST")
        val resolue = properties.bind(actionLiee) as? Map<String, Any?> ?: return
        val checks = if (ChecksProperty in
            properties
        ) {
            properties.bind(ChecksProperty) ?: return
        } else {
            emptyList()
        }
        with(bouton) {
            TypedContent(
                properties[ChildProperty] ?: return,
                properties[VariantProperty] ?: A2uiBasicCatalogV1.Button.Variant.Default,
                resolue,
                properties.bind(AccessibilityProperty),
                checks,
                modifier
            )
        }
    }
}
