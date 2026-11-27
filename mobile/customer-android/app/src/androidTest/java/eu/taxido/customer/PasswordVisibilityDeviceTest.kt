package eu.taxido.customer
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.ui.design.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
class PasswordVisibilityDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun independentFieldsPreserveTextSelectionFocusAndBounds() {
        lateinit var view: android.view.View
        val values=mutableStateListOf("", "")
        var entered by mutableStateOf(true)
        compose.setContent { view=androidx.compose.ui.platform.LocalView.current; TaxidoDesignTheme { Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            if(entered) values.forEachIndexed { index,value -> key(index) { var visible by remember { mutableStateOf(false) }
                        TaxidoTextField(value,{ values[index]=it },"Heslo $index",singleLine=true,
                            visualTransformation=if(visible) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Password),
                            trailingIcon={ PasswordVisibilityToggle(visible,true){visible=!visible} }) } }
        } } }
        val first=compose.onAllNodes(hasSetTextAction())[0]
        first.performClick(); compose.waitUntil(5000) { androidx.core.view.ViewCompat.getRootWindowInsets(view)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())==true }; first.performTextInput("synthetic-password"); first.performTextInputSelection(androidx.compose.ui.text.TextRange(2,5))
        first.assertIsFocused()
        val bounds=first.fetchSemanticsNode().boundsInRoot
        compose.onAllNodesWithContentDescription("Zobraziť heslo")[0].assertWidthIsAtLeast(androidx.compose.ui.unit.Dp(48f)).assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick()
        first.assertIsFocused().assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange,androidx.compose.ui.text.TextRange(2,5)))
        assertEquals(bounds,first.fetchSemanticsNode().boundsInRoot)
        assertTrue(androidx.core.view.ViewCompat.getRootWindowInsets(view)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())==true)
        assertEquals("synthetic-password",values[0])
        compose.onAllNodesWithContentDescription("Zobraziť heslo").assertCountEquals(1)
        repeat(8) { compose.onAllNodesWithContentDescription(if(it%2==0) "Skryť heslo" else "Zobraziť heslo")[0].let { node ->
            if(it%2==0) node.performClick() else compose.onAllNodesWithContentDescription("Zobraziť heslo")[0].performClick()
        } }
        compose.onNodeWithContentDescription("Skryť heslo").assertExists()
        compose.runOnIdle { entered=false };compose.waitForIdle();compose.runOnIdle { entered=true }
        compose.onAllNodesWithContentDescription("Zobraziť heslo").assertCountEquals(2)
        compose.runOnIdle { values[0]="" }
        if(InstrumentationRegistry.getArguments().getString("visibilityCapture")=="true") {
            compose.onAllNodesWithContentDescription("Zobraziť heslo")[1].performClick()
            val file=java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,"auth-ux02.png")
            file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
        }
    }
}
