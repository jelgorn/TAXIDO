package eu.taxido.mobile

import eu.taxido.mobile.feature.account.supportMailUri
import org.junit.Assert.assertEquals
import org.junit.Test

class SupportContactTest {
    @Test fun buildCarriesTheConfirmedSupportAddress() = assertEquals("satan.sebast@gmail.com", BuildConfig.SUPPORT_EMAIL)

    @Test fun mailCarriesOnlyTheSubject() {
        val encode = { value: String -> java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20") }
        assertEquals("mailto:help@taxido.test?subject=" + encode("TAXIDO – podpora vodiča"), supportMailUri("help@taxido.test", encode))
    }
}
