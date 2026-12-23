package eu.taxido.mobile.macrobenchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regenerates app/src/main/baselineProfiles. The target must be built with -Ptaxido.profileGeneration=true
 * (release code with readable names; R8 rewrites the rules in every later build) and be signed in to a synthetic backend.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfile {
    @get:Rule val profile = BaselineProfileRule()

    /** Cold start into the signed-in home; also lays these classes out first in the dex files. */
    @Test fun startup() {
        requireSignedIn()
        profile.collect(packageName = TARGET, includeInStartupProfile = true) {
            signedInHome()
            pressHome()
            killProcess()
            launchHome()
        }
    }

    @Test fun sections() {
        requireSignedIn()
        profile.collect(packageName = TARGET) {
            signedInHome()
            for (section in listOf("História", "Zárobky", "Účet")) {
                open(section)
                scroll()
            }
            open("Jazdiť")
        }
    }
}
