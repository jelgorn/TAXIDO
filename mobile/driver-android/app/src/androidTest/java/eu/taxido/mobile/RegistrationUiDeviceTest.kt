package eu.taxido.mobile

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.registration.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

/** The real registration screens and repository over a scripted transport; the photo is a synthetic colour field. */
class RegistrationUiDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val server = Server()
    private lateinit var auth: AuthRepository
    private lateinit var photo: Uri
    private var generation by mutableIntStateOf(0)

    @Before fun open() {
        photo = Uri.fromFile(File(compose.activity.cacheDir, "synthetic.jpg").apply {
            outputStream().use { Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }
        })
        auth = AuthRepository(server, object : SessionStore {
            private var value: StoredRefresh? = null
            override fun load() = value
            override fun save(value: StoredRefresh) { this.value = value }
            override fun clear() { value = null }
        })
        runBlocking { auth.login("driver@example.test", "test-only") }
    }

    @Test fun aFailedPhotoIsSentAgainWithoutPickingAndARefusedOneHasToBeReplaced() {
        server.personal = true; server.files += PhotoKind.PROFILE
        show()
        waitText("Vodičský preukaz")
        server.uploadFailure = Failure.NETWORK
        pick(0)
        waitText(photoError(Failure.NETWORK))
        assertFalse(PhotoKind.LICENCE_FRONT in server.files)
        server.uploadFailure = null
        click("Skúsiť nahrať znova")
        compose.waitUntil(10_000) { PhotoKind.LICENCE_FRONT in server.files }
        waitGone(photoError(Failure.NETWORK))
        assertEquals(1, server.picked)
        assertArrayEquals(server.sent[0], server.sent[1])

        server.uploadFailure = Failure.BAD_REQUEST
        pick(1)
        waitText(photoError(Failure.BAD_REQUEST))
        compose.onNodeWithText("Skúsiť nahrať znova").assertDoesNotExist()
        click("Pokračovať")
        waitText("Nahrajte obe strany preukazu.")
        server.uploadFailure = null
        pick(1)
        compose.waitUntil(10_000) { PhotoKind.LICENCE_BACK in server.files }
        click("Pokračovať")
        waitText("Vaše vozidlo")
    }

    @Test fun typedVehicleSurvivesOtherStepsAndARestartAndTheCompletedStateIsClear() {
        server.personal = true
        server.files += listOf(PhotoKind.PROFILE, PhotoKind.LICENCE_FRONT, PhotoKind.LICENCE_BACK)
        show()
        waitText("Vaše vozidlo")
        type("Značka", "Synthetic")
        compose.onNodeWithContentDescription("Späť").performScrollTo().performClick()
        waitText("Vodičský preukaz")
        click("Pokračovať")
        waitText("Synthetic")
        for ((label, value) in listOf("Model" to "Sedan", "Rok výroby" to "2022", "Farba" to "Biela", "EČV" to "BA000AA",
            "Počet miest pre cestujúcich" to "4")) type(label, value)
        click("Dokončiť registráciu")
        waitText("Nahrajte fotografiu vozidla.")
        assertTrue(server.vehicle.orEmpty().contains("BA000AA"))

        // A new process has only what the server holds.
        generation++
        waitText("Sedan")
        pick(0)
        compose.waitUntil(10_000) { PhotoKind.VEHICLE in server.files }
        click("Dokončiť registráciu")
        waitText("Váš profil je pripravený.")
        compose.onNodeWithText("Dokončenie profilu ešte neoprávňuje prijímať jazdy.", substring = true).assertExists()
        generation++
        waitText("Váš profil je pripravený.")
    }

    @Test fun aDocumentLostOnTheServerReturnsTheDriverToItsStep() {
        server.personal = true
        server.files += PhotoKind.entries
        server.vehicle = """{"brand":"Synthetic","model":"Sedan","year":2022,"color":"Biela","plate":"BA000AA","seats":4}"""
        show()
        waitText("Sedan")
        server.files -= PhotoKind.LICENCE_BACK
        click("Dokončiť registráciu")
        waitText("Vodičský preukaz")
        waitText("Zatiaľ nenahraté")
        assertFalse(server.completed)
    }

    private fun show() {
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    server.picked++
                    dispatchResult(requestCode, photo)
                }
            }
        }
        val epoch = auth.state.value.epoch
        compose.setContent {
            eu.taxido.mobile.core.ui.TaxidoTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    key(generation) { RegistrationFlow(auth, epoch, {}, {}) }
                }
            }
        }
    }
    private fun pick(slot: Int) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Vybrať z galérie") and isEnabled()).fetchSemanticsNodes().size > slot }
        compose.onAllNodesWithText("Vybrať z galérie")[slot].performScrollTo().performClick()
    }
    private fun type(label: String, value: String) =
        compose.onNode(hasSetTextAction() and (hasText(label) or hasContentDescription(label))).performScrollTo().performTextReplacement(value)
    private fun waitText(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun waitGone(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    private fun click(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text) and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(text) and hasClickAction()).performClick()
    }

    private class Server : AuthApi {
        @Volatile var personal = false
        @Volatile var vehicle: String? = null
        @Volatile var files = emptySet<PhotoKind>()
        @Volatile var completed = false
        @Volatile var uploadFailure: Failure? = null
        @Volatile var picked = 0
        val sent = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        private val identity = Identity(UUID.randomUUID(), "driver@example.test", setOf(Role.CUSTOMER))
        private fun tokens() = Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(86400))
        private fun view() = """{"email":"driver@example.test","firstName":${if (personal) "\"Test\"" else null},
            "lastName":${if (personal) "\"Vodič\"" else null},"phone":${if (personal) "\"+421900000000\"" else null},
            "termsAccepted":$personal,"vehicle":$vehicle,"files":{${files.joinToString { "\"$it\":\"${it.ordinal}\"" }}},"completed":$completed}"""
        override suspend fun login(email: String, password: String, epoch: Long) = tokens()
        override suspend fun refresh(token: String, attempt: String, epoch: Long) = tokens()
        override suspend fun me(access: String, epoch: Long) = identity
        override suspend fun logout(refresh: String, epoch: Long) = Unit
        override fun cancelBefore(epoch: Long) = Unit
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String {
            when (path.substringAfter("/api/v1/driver-registration")) {
                "/vehicle" -> vehicle = body
                "/complete" -> if (!personal || vehicle == null || files.size < 4) throw AuthException(Failure.CONFLICT) else completed = true
            }
            return view()
        }
        override suspend fun upload(path: String, jpeg: ByteArray, access: String, epoch: Long, progress: (Float) -> Unit): String {
            sent += jpeg
            progress(.5f)
            uploadFailure?.let { throw AuthException(it) }
            progress(1f)
            files = files + PhotoKind.valueOf(path.substringAfterLast('/'))
            return view()
        }
    }
}
