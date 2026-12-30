package atelier.mobile.essai

import android.app.Application
import android.app.Instrumentation
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResultUtils.matchesCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.SpeakableTextPresentCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.TouchTargetSizeCheck
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import org.hamcrest.CoreMatchers.anyOf
import org.hamcrest.CoreMatchers.not

class LanceurEssais : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(cl, ApplicationEssais::class.java.name, context)
}

internal fun configurationEssai(application: Application, sombre: Boolean, bloc: () -> Unit) {
    if (Build.VERSION.SDK_INT < 34) error("Les parcours communs demandent Android 14 ou plus.")
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val police = instrumentation.shell("settings get system font_scale")
    val modes = requireNotNull(application.getSystemService(UiModeManager::class.java))
    try {
        instrumentation.shell("settings put system font_scale 2.0")
        modes.setApplicationNightMode(
            if (sombre) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
        )
        val limite = System.nanoTime() + 5_000_000_000L
        while (application.resources.configuration.fontScale != 2f && System.nanoTime() < limite) {
            Thread.sleep(50)
        }
        bloc()
    } finally {
        modes.setApplicationNightMode(UiModeManager.MODE_NIGHT_AUTO)
        val anciennePolice = police.toFloatOrNull()
        instrumentation.shell(
            if (anciennePolice == null) {
                "settings delete system font_scale"
            } else {
                "settings put system font_scale $anciennePolice"
            }
        )
    }
}

private fun Instrumentation.shell(commande: String): String =
    ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(commande))
        .bufferedReader().use { it.readText().trim() }

internal fun accessibiliteEssai(compose: ComposeTestRule) {
    if (Build.VERSION.SDK_INT < 34) return
    compose.enableAccessibilityChecks(
        AccessibilityValidator().setRunChecksFromRootView(true).setCaptureScreenshots(false)
            .setSuppressingResultMatcher(
                not(
                    anyOf(
                        matchesCheck(SpeakableTextPresentCheck::class.java),
                        matchesCheck(TouchTargetSizeCheck::class.java)
                    )
                )
            )
    )
}

internal fun verifierAccessibilite(compose: ComposeTestRule) {
    compose.onAllNodes(isRoot()).tryPerformAccessibilityChecks()
}
