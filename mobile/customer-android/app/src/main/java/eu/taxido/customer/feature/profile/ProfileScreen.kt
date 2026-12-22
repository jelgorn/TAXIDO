package eu.taxido.customer.feature.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.core.ui.onBlur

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
    val left = remember(state.editing, state.epoch) { mutableStateSetOf<String>() }
    // A save asks about every field, so the remaining errors stay while the user corrects one of them.
    val save = { focus.clearFocus(); keyboard?.hide(); left.addAll(state.form.inputErrors().keys); model.save() }
    val phase = state.presentation()
    val title = if (state.loaded && state.profile == null) "Doplňte svoj profil" else if (state.editing) "Úprava profilu" else "Môj profil"
    TaxidoFormLayout(title, "", showBrand = false, refreshing = state.refreshing, refreshEnabled = !state.busy && !state.editing,
        refresh = model::reload) {
        TaxidoButton(if (state.editing && state.profile != null) "Zrušiť úpravu" else "Späť na účet", back,
            Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, !state.busy)
        // The rules are explained at the fields; the summary only says that something needs attention.
        TaxidoFormFeedback(if (state.failure == null && state.errors.isNotEmpty()) stringResource(R.string.auth_check_fields) else state.message,
            when (phase) {
                ProfilePresentation.SAVED_CONFIRMED -> TaxidoFeedbackTone.SUCCESS
                ProfilePresentation.SAVE_UNCONFIRMED -> TaxidoFeedbackTone.WARNING
                ProfilePresentation.ERROR -> TaxidoFeedbackTone.ERROR
                else -> TaxidoFeedbackTone.INFO
            })
        if (phase == ProfilePresentation.LOADING) TaxidoSurface(Modifier.fillMaxWidth()) {
            Text("Načítavame profil…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            // Name, phone, language and the edit button of the loaded card.
            TaxidoLoadingSkeleton(label = null) {
                TaxidoSkeletonBlock(Modifier.fillMaxWidth(.6f).height(32.dp))
                repeat(2) {
                    TaxidoSkeletonBlock(Modifier.fillMaxWidth(.3f).height(14.dp))
                    TaxidoSkeletonBlock(Modifier.fillMaxWidth(.5f).height(22.dp))
                }
                TaxidoSkeletonBlock(Modifier.fillMaxWidth().height(56.dp))
            }
        }
        if (state.loaded && state.editing) ProfileEditor(state, left, model::change, save)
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
        TaxidoButton("Načítať profil znova", model::reload, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY,
            !state.busy && !state.refreshing)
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
private fun ProfileEditor(state: ProfileState, left: MutableSet<String>, change: (ProfileForm) -> Unit, save: () -> Unit) {
    val form = state.form
    val errors = state.visibleErrors(left)
    // After a rejected save the first wrong field may be off screen; focus stays free, so the keyboard does not reopen.
    val firstError = remember { BringIntoViewRequester() }
    val rejected = state.errors.keys.firstOrNull()
    LaunchedEffect(state.errors) { if (rejected != null) firstError.bringIntoView() }
    @Composable fun field(name: String, value: String) = Modifier.onBlur { if (value.isNotEmpty()) left += name }
        .then(if (name == rejected) Modifier.bringIntoViewRequester(firstError) else Modifier)
    val focus = LocalFocusManager.current
    val next = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) })
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            TaxidoTextField(form.firstName, { left -= "firstName"; change(form.copy(firstName = it)) }, "Meno", field("firstName", form.firstName), enabled = !state.busy,
                singleLine = true, error = errors["firstName"], keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), keyboardActions = next)
            TaxidoTextField(form.lastName, { left -= "lastName"; change(form.copy(lastName = it)) }, "Priezvisko", field("lastName", form.lastName), enabled = !state.busy,
                singleLine = true, error = errors["lastName"], keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), keyboardActions = next)
            TaxidoTextField(form.phoneNumber, { left -= "phoneNumber"; change(form.copy(phoneNumber = it)) }, "Telefón", field("phoneNumber", form.phoneNumber), enabled = !state.busy,
                singleLine = true, error = errors["phoneNumber"], supportingText = "Medzinárodný formát, napríklad +421900000000.",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }))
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
                            .selectable(selected, interactionSource = interactions, indication = LocalIndication.current, enabled = !state.busy,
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
