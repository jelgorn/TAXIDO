package eu.taxido.customer.feature.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import eu.taxido.customer.core.ui.design.*

@Composable
fun ProfileScreen(state: ProfileState, model: ProfileViewModel, home: () -> Unit = {}, logout: () -> Unit = {}) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val back: () -> Unit = {
        if (!state.busy) {
            focus.clearFocus(); keyboard?.hide()
            if (state.editing && state.profile != null) model.cancel() else home()
        }
    }
    BackHandler { back() }
    val save = { focus.clearFocus(); keyboard?.hide(); model.save() }
    val phase = state.presentation()
    val title = if (state.loaded && state.profile == null) "Doplňte svoj profil" else if (state.editing) "Úprava profilu" else "Môj profil"
    TaxidoFormLayout(title, if (state.editing) "Kontaktné údaje pre vaše budúce cesty. Uloženie potvrdí služba TAXIDO."
        else "Vaše kontaktné údaje potvrdené službou TAXIDO.") {
        TaxidoButton(if (state.editing && state.profile != null) "Zrušiť úpravu" else "Späť na úvod", back,
            Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, !state.busy)
        state.message?.let {
            TaxidoFormFeedback(it, when (phase) {
                ProfilePresentation.SAVED_CONFIRMED -> TaxidoFeedbackTone.SUCCESS
                ProfilePresentation.SAVE_UNCONFIRMED -> TaxidoFeedbackTone.WARNING
                ProfilePresentation.ERROR -> TaxidoFeedbackTone.ERROR
                else -> TaxidoFeedbackTone.INFO
            })
        }
        if (phase == ProfilePresentation.LOADING) TaxidoSurface(Modifier.fillMaxWidth()) {
            Text("Načítavame profil…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Spacer(Modifier.height(TaxidoSpacing.base))
            CircularProgressIndicator(Modifier.semantics { contentDescription = "Načítavanie profilu" })
        }
        if (state.loaded && state.editing) ProfileEditor(state, model::change, save)
        else if (state.loaded && state.profile != null && !state.busy) {
            val profile = state.profile
            TaxidoSurface(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.lg)) {
                    Text("${profile.firstName} ${profile.lastName}", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                    ProfileValue("Telefón", profile.phoneNumber)
                    ProfileValue("Preferovaný jazyk", if (profile.preferredLanguage == "sk") "Slovenčina" else "English")
                    TaxidoButton("Upraviť profil", model::edit, Modifier.fillMaxWidth(), enabled = !state.busy)
                }
            }
        }
        TaxidoButton("Načítať profil znova", model::reload, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, !state.busy)
        TaxidoButton("Odhlásiť sa", logout, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, !state.busy)
    }
}

@Composable
private fun ProfileValue(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.xs), modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Text(label, color = LocalTaxidoColors.current.mutedForeground, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ProfileEditor(state: ProfileState, change: (ProfileForm) -> Unit, save: () -> Unit) {
    val form = state.form
    val focus = LocalFocusManager.current
    val next = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) })
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            TaxidoTextField(form.firstName, { change(form.copy(firstName = it)) }, "Meno", enabled = !state.busy,
                singleLine = true, error = state.errors["firstName"], keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), keyboardActions = next)
            TaxidoTextField(form.lastName, { change(form.copy(lastName = it)) }, "Priezvisko", enabled = !state.busy,
                singleLine = true, error = state.errors["lastName"], keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), keyboardActions = next)
            TaxidoTextField(form.phoneNumber, { change(form.copy(phoneNumber = it)) }, "Telefón", enabled = !state.busy,
                singleLine = true, error = state.errors["phoneNumber"], supportingText = "Medzinárodný formát, napríklad +421900000000.",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next), keyboardActions = next)
            Text("Preferovaný jazyk", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                for ((value, label) in listOf("sk" to "Slovenčina", "en" to "English")) {
                    val selected = value == form.preferredLanguage
                    val c = LocalTaxidoColors.current
                    val interactions = remember { MutableInteractionSource() }
                    val focused by interactions.collectIsFocusedAsState()
                    Surface(color = if (selected) c.selected else c.surface, shape = MaterialTheme.shapes.small,
                        border = BorderStroke(if (focused) TaxidoDimensions.focusWidth else TaxidoDimensions.focusWidth / 3,
                            if (focused) c.focus else if (selected) c.primary else c.border)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = TaxidoDimensions.touchMin)
                            .selectable(selected, interactionSource = interactions, indication = null, enabled = !state.busy,
                                role = Role.RadioButton) { change(form.copy(preferredLanguage = value)) }
                            .padding(TaxidoSpacing.base), horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                            RadioButton(selected, onClick = null, enabled = !state.busy)
                            Text(label, color = if (selected) c.onSelected else c.foreground)
                        }
                    }
                }
            }
            TaxidoButton("Uložiť profil", save, Modifier.fillMaxWidth(), enabled = !state.busy, loading = state.busy)
        }
    }
}
