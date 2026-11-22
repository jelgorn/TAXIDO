package eu.taxido.customer.feature.authentication

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.text.input.*
import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.registration.VerificationScreen

@Composable
fun AccountScreen(form: AccountForm, session: SessionState, model: AccountViewModel) {
    val enabled = form.enabled(session)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val submit = { focus.clearFocus(); keyboard?.hide(); model.submit() }
    val back: () -> Unit = { focus.clearFocus(); keyboard?.hide(); form.previousPage()?.let(model::open) }
    // The native IME consumes the first system Back before this callback.
    BackHandler(form.page != AccountPage.LOGIN || !enabled) { if (enabled) back() }
    key(form.page) {
        TaxidoFormLayout(form.page.title(), form.page.supporting()) {
            session.logoutResult?.let { TaxidoFormFeedback(it.message()) }
            TaxidoSurface(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                    if (form.page != AccountPage.RESET_CONFIRM) TaxidoTextField(form.email, model::email, "E-mail",
                        modifier = Modifier.semantics { contentType = ContentType.EmailAddress },
                        enabled = enabled, singleLine = true, error = form.errors["email"],
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email,
                            imeAction = if (form.page == AccountPage.RESET_REQUEST) ImeAction.Done else ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }, onDone = { submit() }))
                    when (form.page) {
                        AccountPage.LOGIN, AccountPage.REGISTER -> AccountPasswordField("Heslo", form.password, enabled,
                            form.errors["password"], form.page != AccountPage.LOGIN, model::password, submit)
                        AccountPage.VERIFY -> VerificationScreen(form.code, enabled, model::code, model::resend, form.errors["code"], submit)
                        AccountPage.RESET_CONFIRM -> {
                            TaxidoTextField(form.token, model::token, "Token z e-mailu", enabled = enabled,
                                singleLine = true, error = form.errors["token"], supportingText = "43 znakov z doručenej správy. Token nikomu neposielajte.",
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                                keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }))
                            AccountPasswordField("Nové heslo", form.password, enabled, form.errors["password"], true, model::password, submit)
                        }
                        AccountPage.RESET_REQUEST -> Unit
                    }
                    form.message?.let { TaxidoFormFeedback(it, if (form.failure != null || form.errors.isNotEmpty()) TaxidoFeedbackTone.ERROR else TaxidoFeedbackTone.INFO) }
                    session.failure?.let { TaxidoFormFeedback(it.message(), TaxidoFeedbackTone.ERROR) }
                    TaxidoButton(form.page.action(), submit, Modifier.fillMaxWidth(), enabled = enabled, loading = form.busy || session.busy)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                if (form.page == AccountPage.LOGIN) {
                    TaxidoButton("Vytvoriť účet", { model.open(AccountPage.REGISTER) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, enabled)
                    TaxidoButton("Zabudli ste heslo?", { model.open(AccountPage.RESET_REQUEST) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled)
                    TaxidoButton("Mám overovací kód", { model.open(AccountPage.VERIFY) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled)
                } else {
                    if (form.page == AccountPage.RESET_REQUEST) TaxidoButton("Už mám token z e-mailu", { model.open(AccountPage.RESET_CONFIRM) },
                        Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, enabled)
                    TaxidoButton("Späť na prihlásenie", back, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled)
                }
            }
        }
    }
}

/** Visibility lives only in this composition, never SavedState. Below-field toggle fits large text. */
@Composable
private fun AccountPasswordField(label: String, value: String, enabled: Boolean, error: String?, newPassword: Boolean,
    change: (String) -> Unit, submit: () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    TaxidoTextField(value, change, label, modifier = Modifier.semantics {
        contentType = if (newPassword) ContentType.NewPassword else ContentType.Password
    }, enabled = enabled, singleLine = true, error = error,
        supportingText = if (newPassword) "Heslo: 12–128 znakov podľa pravidiel služby." else null,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }))
    TaxidoButton(if (visible) "Skryť heslo" else "Zobraziť heslo", { visible = !visible },
        Modifier.fillMaxWidth(), variant = TaxidoButtonVariant.TEXT, enabled = enabled)
}
