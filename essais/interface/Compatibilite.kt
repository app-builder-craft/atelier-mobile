package atelier.mobile.interfaceui

import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import kotlinx.serialization.Serializable

@Serializable
internal data object Temoin : NavKey

internal class ModeleTemoin : ViewModel()

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
internal fun Compatibilite(contenu: @Composable () -> Unit) {
    val pile = rememberNavBackStack(Temoin)
    val directive = calculatePaneScaffoldDirective(currentWindowAdaptiveInfoV2())
    val scene = rememberListDetailSceneStrategy<NavKey>(directive = directive)
    NavDisplay(
        backStack = pile,
        sceneStrategies = listOf(scene),
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator()
        ),
        entryProvider = entryProvider {
            entry<Temoin> {
                viewModel<ModeleTemoin>()
                contenu()
            }
        }
    )
}
