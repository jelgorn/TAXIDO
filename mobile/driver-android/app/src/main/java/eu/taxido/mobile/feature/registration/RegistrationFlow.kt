package eu.taxido.mobile.feature.registration

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.text.input.KeyboardType
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.session.SessionStatusScreen
import kotlinx.coroutines.launch

/** The server draft of the signed-in account. The server is the only saved copy, so any restart resumes from it. */
class RegistrationFlowState(private val auth: AuthRepository, private val epoch: Long) {
    var registration by mutableStateOf<Registration?>(null)
        private set
    var loadFailure by mutableStateOf<Failure?>(null)
        private set

    private suspend fun apply(method: String, path: String, body: String? = null) {
        registration = Registration.parse(auth.request(method, path, body, expectedEpoch = epoch))
    }
    suspend fun load() {
        loadFailure = null
        try { apply("GET", BASE) } catch (error: AuthException) { loadFailure = error.failure }
    }
    suspend fun personal(firstName: String, lastName: String, phone: String) =
        apply("PUT", "$BASE/personal", personalBody(firstName, lastName, phone))
    suspend fun vehicle(vehicle: RegistrationVehicle) = apply("PUT", "$BASE/vehicle", vehicle.body())
    suspend fun complete() = apply("POST", "$BASE/complete")
    suspend fun upload(kind: PhotoKind, jpeg: ByteArray, progress: (Float) -> Unit) {
        registration = Registration.parse(auth.upload(kind.path, jpeg, epoch, progress))
    }
    /** A missing preview is not an error; the slot still says that the photo is stored. */
    suspend fun image(kind: PhotoKind): android.graphics.Bitmap? = try {
        val bytes = auth.registrationImage(kind.path, epoch)
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
    } catch (_: AuthException) { null }

    private companion object { const val BASE = "/api/v1/driver-registration" }
}

/** Registration of a signed-in account that is not a driver yet. Bottom navigation is not part of it. */
@Composable
fun RegistrationFlow(auth: AuthRepository, epoch: Long, onContinue: () -> Unit, onLogout: () -> Unit) {
    val flow = remember(auth, epoch) { RegistrationFlowState(auth, epoch) }
    val scope = rememberCoroutineScope()
    var shown by rememberSaveable { mutableStateOf<RegistrationStep?>(null) }
    LaunchedEffect(flow) { flow.load() }
    val registration = flow.registration
    if (registration == null) {
        val failure = flow.loadFailure
        if (failure == null) SessionStatusScreen("Načítavame registráciu…", "", loading = true)
        else SessionStatusScreen("Registráciu sa nepodarilo načítať", registrationError(failure),
            "Skúsiť znova", { scope.launch { flow.load() } }, "Odhlásiť sa", onLogout)
        return
    }
    if (registration.completed) {
        SessionStatusScreen("Váš profil je pripravený.",
            "Dokončenie profilu ešte neoprávňuje prijímať jazdy. Oprávnenie sa overuje samostatne.",
            "Pokračovať", onContinue)
        return
    }
    val step = shown ?: registration.resumeStep()
    // Fixed once chosen: a finished upload must not leave the step before the driver has seen the photo.
    LaunchedEffect(shown) { if (shown == null) shown = step }
    // Typed values that were not sent yet survive a visit to another step.
    val inputs = rememberSaveableStateHolder()
    val previous = RegistrationStep.entries.getOrNull(step.ordinal - 1)
    BackHandler(previous != null) { shown = previous }
    AnimatedContent(step, transitionSpec = { fadeIn(DriverMotion.screen()) togetherWith fadeOut(DriverMotion.screen()) },
        label = "registrationStep") { current ->
        inputs.SaveableStateProvider(current.name) {
            StepContent(flow, current, number = current.ordinal + 1,
                back = RegistrationStep.entries.getOrNull(current.ordinal - 1)?.let { { shown = it } },
                logout = onLogout.takeIf { current == RegistrationStep.PERSONAL }, incomplete = { shown = null }) {
                shown = RegistrationStep.entries.getOrNull(current.ordinal + 1) ?: current
            }
        }
    }
}

/**
 * One step of the registration, also used to edit a single part of a finished profile ([number] is null then).
 * [incomplete] runs when the server refuses to finish because something is missing; the draft is current by then.
 */
@Composable
fun StepContent(flow: RegistrationFlowState, step: RegistrationStep, number: Int?, back: (() -> Unit)?,
    logout: (() -> Unit)? = null, incomplete: () -> Unit = {}, next: () -> Unit) {
    val registration = flow.registration ?: return
    val scope = rememberCoroutineScope()
    var busy by remember(step) { mutableStateOf(false) }
    var failure by remember(step) { mutableStateOf<String?>(null) }
    var errors by remember(step) { mutableStateOf(emptyMap<String, String>()) }
    /** [action] returns whether the step is finished. */
    fun run(action: suspend () -> Boolean) {
        if (busy) return
        busy = true; failure = null
        scope.launch {
            try { if (action()) next() }
            catch (error: AuthException) {
                failure = registrationError(error.failure)
                if (error.failure == Failure.CONFLICT) { flow.load(); incomplete() }
            }
            finally { busy = false }
        }
    }
    val editing = number == null
    val action = if (editing) "Uložiť" else if (step == RegistrationStep.VEHICLE) "Dokončiť registráciu" else "Pokračovať"
    when (step) {
        RegistrationStep.PERSONAL -> {
            val open = rememberWebPage()
            var firstName by rememberSaveable { mutableStateOf(registration.firstName) }
            var lastName by rememberSaveable { mutableStateOf(registration.lastName) }
            val (storedPrefix, storedNumber) = splitPhone(registration.phone)
            var prefix by rememberSaveable { mutableStateOf(storedPrefix) }
            var phone by rememberSaveable { mutableStateOf(storedNumber) }
            var accepted by rememberSaveable { mutableStateOf(registration.termsAccepted) }
            StepScreen(step.title, action, {
                val number164 = fullPhone(prefix, phone)
                errors = buildMap {
                    if (firstName.isBlank() || firstName.trim().length > 50) put("firstName", "Zadajte meno.")
                    if (lastName.isBlank() || lastName.trim().length > 49) put("lastName", "Zadajte priezvisko.")
                    if (number164 == null) put("phone", "Zadajte platné telefónne číslo.")
                    if (!accepted) put("terms", "Bez súhlasu s podmienkami nemožno pokračovať.")
                }
                if (errors.isEmpty() && number164 != null) run { flow.personal(firstName, lastName, number164); true }
            }, back = back, step = number, loading = busy) {
                DriverText(registration.email, 15, color = DriverStyle.muted)
                Field("Meno", firstName, { firstName = it }, errors["firstName"], enabled = !busy)
                Field("Priezvisko", lastName, { lastName = it }, errors["lastName"], enabled = !busy)
                PhoneFields(prefix, phone, { prefix = it }, { phone = it }, errors["phone"], !busy)
                if (!registration.termsAccepted) TermsAcceptance(accepted, { accepted = it }, errors["terms"], open, !busy)
                failure?.let { DriverFeedback("server", it) }
                logout?.let { DriverTextButton("Odhlásiť sa", it) }
            }
        }
        RegistrationStep.PHOTO -> StepScreen(step.title, action, {
            if (!registration.done(step)) failure = "Najprv nahrajte fotografiu." else next()
        }, back = back, step = number) {
            DriverText("Zákazník podľa nej spozná svojho vodiča.", 15, color = DriverStyle.muted)
            PhotoSlot(flow, PhotoKind.PROFILE, "Fotografia vodiča", 2048)
            failure?.let { DriverFeedback("server", it) }
        }
        RegistrationStep.LICENCE -> StepScreen(step.title, action, {
            if (!registration.done(step)) failure = "Nahrajte obe strany preukazu." else next()
        }, back = back, step = number) {
            PhotoSlot(flow, PhotoKind.LICENCE_FRONT, "Predná strana", 2048)
            PhotoSlot(flow, PhotoKind.LICENCE_BACK, "Zadná strana", 2048)
            failure?.let { DriverFeedback("server", it) }
        }
        RegistrationStep.VEHICLE -> {
            val saved = registration.vehicle ?: RegistrationVehicle()
            var brand by rememberSaveable { mutableStateOf(saved.brand) }
            var model by rememberSaveable { mutableStateOf(saved.model) }
            var year by rememberSaveable { mutableStateOf(saved.year) }
            var color by rememberSaveable { mutableStateOf(saved.color) }
            var plate by rememberSaveable { mutableStateOf(saved.plate) }
            var seats by rememberSaveable { mutableStateOf(saved.seats) }
            StepScreen(step.title, action, {
                val vehicle = RegistrationVehicle(brand, model, year, color, plate, seats)
                errors = vehicle.errors(java.time.Year.now().value)
                val photo = PhotoKind.VEHICLE in registration.files
                failure = if (photo) null else "Nahrajte fotografiu vozidla."
                if (errors.isEmpty()) run {
                    // Saved even without the photo, so closing the app now loses nothing that was typed.
                    flow.vehicle(vehicle)
                    if (!photo) failure = "Nahrajte fotografiu vozidla."
                    else if (!editing) flow.complete()
                    photo
                }
            }, back = back, step = number, loading = busy) {
                Field("Značka", brand, { brand = it }, errors["brand"], enabled = !busy)
                Field("Model", model, { model = it }, errors["model"], enabled = !busy)
                Field("Rok výroby", year, { year = it }, errors["year"], KeyboardType.Number, enabled = !busy)
                Field("Farba", color, { color = it }, errors["color"], enabled = !busy)
                Field("EČV", plate, { plate = it }, errors["plate"], enabled = !busy)
                Field("Počet miest pre cestujúcich", seats, { seats = it }, errors["seats"], KeyboardType.Number, last = true, enabled = !busy)
                PhotoSlot(flow, PhotoKind.VEHICLE, "Fotografia vozidla", 1600)
                failure?.let { DriverFeedback("server", it) }
            }
        }
    }
}
