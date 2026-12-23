package eu.taxido.customer

import androidx.compose.animation.core.*
import eu.taxido.customer.core.ui.design.TaxidoMotionTokens
import org.junit.Assert.*
import org.junit.Test

class NavigationMotionTest {
    private fun animation(spec: AnimationSpec<Float>,target: Float) = TargetBasedAnimation(spec,Float.VectorConverter,0f,target)
    @Test fun compareCurvesAndSpatialTimingForOneAndTwoCells() {
        val specs=linkedMapOf(
            "previous450" to spring<Float>(1f,450f),
            "mediumLow400" to spring<Float>(Spring.DampingRatioNoBouncy,Spring.StiffnessMediumLow,3f),
            "fastOutSlowIn" to tween<Float>(300,easing=FastOutSlowInEasing),
            "customBezier" to tween<Float>(300,easing=CubicBezierEasing(.2f,0f,0f,1f)),
            "navigation600" to TaxidoMotionTokens.spatialSpring(3f))
        for(target in listOf(320f,640f)) {
            println("target=$target " + specs.mapValues { animation(it.value,target).durationNanos/1_000_000 })
            val current=animation(TaxidoMotionTokens.spatialSpring(3f),target)
            assertTrue(current.durationNanos/1_000_000 in 250..340)
            var previous=0f
            for(ms in 0L..current.durationNanos/1_000_000 step 8) {
                val value=current.getValueFromNanos(ms*1_000_000)
                assertTrue(value>=previous-.001f);assertTrue(value<=target+.001f);previous=value
            }
        }
    }
    @Test fun sharedContractKeepsApprovedTimingAndNeverBounces() {
        assertEquals(90,TaxidoMotionTokens.pressInMs)
        assertEquals(200,TaxidoMotionTokens.standardMs)
        assertEquals(240,TaxidoMotionTokens.screenMs)
        assertEquals(600f,TaxidoMotionTokens.spatialStiffness,0f)
        assertEquals(240L,animation(TaxidoMotionTokens.screenTween(),1f).durationNanos/1_000_000)
        val sheet=animation(TaxidoMotionTokens.sheetSpring(1f),800f)
        for(ms in 0L..sheet.durationNanos/1_000_000 step 8) assertTrue(sheet.getValueFromNanos(ms*1_000_000)<=800.01f)
    }
    @Test fun liquidEffectIsBoundedAndResolvesAtRest() {
        assertEquals(0f,TaxidoMotionTokens.navigationStretch(0f,320f),0f)
        assertEquals(.06f,TaxidoMotionTokens.navigationStretch(100000f,320f),.0001f)
        assertEquals(TaxidoMotionTokens.navigationStretch(1800f,320f),TaxidoMotionTokens.navigationStretch(-1800f,320f),0f)
        assertEquals(.96f,TaxidoMotionTokens.pressedScale,0f)
    }
}
