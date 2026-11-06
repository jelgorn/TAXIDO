package eu.taxido.mobile

import eu.taxido.mobile.core.navigation.google.mapViewportPadding
import org.junit.Assert.*
import org.junit.Test

class MapViewportPaddingTest {
    @Test fun portraitAndLandscapeProtectAttributionWithoutCollapsingNativeMap() {
        val portrait=mapViewportPadding(393,792,96,0,273)
        assertEquals(273,portrait.bottom);assertEquals(0,portrait.right)
        val landscape=mapViewportPadding(640,420,96,316,0)
        assertEquals(316,landscape.right);assertEquals(0,landscape.bottom)
        for(w in listOf(0,1,360,640)) for(h in listOf(0,1,420,792)) {
            val p=mapViewportPadding(w,h,96,900,900)
            assertTrue(p.top>=0&&p.bottom>=0&&p.right>=0)
            assertTrue(p.top+p.bottom< h || h==0)
            assertTrue(p.right< w || w==0)
        }
    }
}
