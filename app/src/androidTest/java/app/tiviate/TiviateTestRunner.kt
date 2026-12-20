package app.tiviate

import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import app.tiviate.ui.FormFactor
import app.tiviate.data.UiStyle
import app.tiviate.ui.forcedFormFactor
import app.tiviate.ui.theme.forcedUiStyle

/**
 * The TV tests also run on a phone emulator: they get the TV layout (landscape, remote keys) unless the
 * run asks for the phone screens with -Pandroid.testInstrumentationRunnerArguments.phone=true.
 * Every test runs in the Classic style unless the run asks for the other one with
 * -Pandroid.testInstrumentationRunnerArguments.style=minimalist (Settings → Appearance → Style).
 */
class TiviateTestRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle) {
        if (arguments.getString("phone") != "true") forcedFormFactor = FormFactor.TV
        if (arguments.getString("style") == "minimalist") forcedUiStyle = UiStyle.MINIMALIST
        // Sedate TV's new bar on a TV has its own tests (SedatePlayerBarTest); the others keep testing the older panel.
        app.tiviate.ui.player.forcedOldOptionsPanel = true
        super.onCreate(arguments)
    }
}
