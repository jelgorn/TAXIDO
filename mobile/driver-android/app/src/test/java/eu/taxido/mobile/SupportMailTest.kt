package eu.taxido.mobile

import eu.taxido.mobile.core.ui.supportMailUri
import org.junit.Assert.assertEquals
import org.junit.Test

class SupportMailTest {
    private val encode = { value: String -> java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20") }

    @Test fun supportMailCarriesOnlyTheSubject() {
        assertEquals("mailto:help@taxido.test?subject=" + encode("TAXIDO – podpora vodiča"), supportMailUri("help@taxido.test", encode))
    }

    @Test fun theBuildShipsTheConfiguredSupportMailbox() {
        assertEquals("satan.sebast@gmail.com", BuildConfig.SUPPORT_EMAIL)
    }
}
