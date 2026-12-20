package eu.taxido.customer.feature.authentication

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.text.input.*
import eu.taxido.customer.R
import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.registration.VerificationScreen
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountScreen(form: AccountForm, session: SessionState, model: AccountViewModel) {
    val enabled = form.enabled(session)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    var mailUnavailable by remember(form.page) { mutableStateOf(false) }
    var remaining by remember(form.resendAt) { mutableLongStateOf(((form.resendAt - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)) }
    LaunchedEffect(form.resendAt) {
        while (remaining > 0) { delay(1000); remaining = ((form.resendAt - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0) }
    }
    val submit = { focus.clearFocus(); keyboard?.hide(); model.submit() }
    val navigate: (AccountPage) -> Unit = { page -> focus.clearFocus(); keyboard?.hide(); model.open(page) }
    val back: () -> Unit = { focus.clearFocus(); keyboard?.hide(); form.previousPage()?.let(model::open) }
    val imeVisible = WindowInsets.isImeVisible
    BackHandler(!imeVisible && (form.page != AccountPage.LOGIN || !enabled)) {
        if (enabled) back()
    }
    key(form.page) {
        val confirmationFocus = remember { FocusRequester() }
        TaxidoFormLayout(stringResource(form.page.title()), stringResource(form.page.supporting()),
            entry = form.page == AccountPage.LOGIN || form.page == AccountPage.REGISTER) {
            session.logoutResult?.let { TaxidoFormFeedback(it.message()) }
            Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                if (form.page in setOf(AccountPage.LOGIN, AccountPage.REGISTER, AccountPage.RESET_REQUEST)) {
                    TaxidoTextField(form.email, model::email, stringResource(R.string.auth_email),
                        modifier = Modifier.semantics { contentType = ContentType.EmailAddress }, enabled = enabled, singleLine = true,
                        error = form.errors["email"]?.let { stringResource(it) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = if (form.page == AccountPage.RESET_REQUEST) ImeAction.Done else ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }, onDone = { submit() }))
                } else if (form.page in setOf(AccountPage.VERIFY, AccountPage.CHANGE_EMAIL, AccountPage.RESET_SENT)) {
                    Text(form.email, color = LocalTaxidoColors.current.foreground)
                }
                when (form.page) {
                    AccountPage.LOGIN, AccountPage.REGISTER -> AccountPasswordField(R.string.auth_password, form.password, enabled,
                        form.errors["password"], form.page == AccountPage.REGISTER, model::password, submit)
                    AccountPage.VERIFY -> VerificationScreen(form.code, enabled, model::code, form.errors["code"]?.let { stringResource(it) }, submit)
                    AccountPage.CHANGE_EMAIL -> {
                        TaxidoTextField(form.newEmail, model::newEmail, stringResource(R.string.auth_new_email), enabled = enabled, singleLine = true,
                            error = form.errors["newEmail"]?.let { stringResource(it) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }))
                        AccountPasswordField(R.string.auth_password, form.password, enabled, form.errors["password"], false, model::password, submit)
                    }
                    AccountPage.RESET_CONFIRM -> if (AccountValidation.resetToken(form.token)) {
                        AccountPasswordField(R.string.auth_new_password, form.password, enabled, form.errors["password"], true, model::password,
                            { confirmationFocus.requestFocus() }, next = true)
                        AccountPasswordField(R.string.auth_confirm_password, form.confirmation, enabled, form.errors["confirmation"], true, model::confirmation, submit,
                            focusRequester = confirmationFocus)
                    }
                    else -> Unit
                }
                form.message?.takeIf { it != form.page.supporting() }?.let { TaxidoFormFeedback(stringResource(it), if (form.failure != null || form.errors.isNotEmpty() || it == R.string.auth_invalid_link) TaxidoFeedbackTone.ERROR else TaxidoFeedbackTone.INFO) }
                val failure = form.failure ?: session.failure.takeIf { form.page == AccountPage.LOGIN }
                if (form.message == null) failure?.let { TaxidoFormFeedback(stringResource(when (it) {
                    Failure.NETWORK -> R.string.auth_network_error
                    Failure.RATE_LIMITED -> R.string.auth_rate_error
                    Failure.UNAUTHORIZED -> R.string.auth_credentials_error
                    else -> R.string.auth_service_error
                }), TaxidoFeedbackTone.ERROR) }
                if (mailUnavailable) TaxidoFormFeedback(stringResource(R.string.auth_mail_unavailable))
                if (form.page != AccountPage.RESET_CONFIRM || AccountValidation.resetToken(form.token)) {
                    TaxidoButton(stringResource(form.page.action()), {
                        if (form.page == AccountPage.RESET_SENT) {
                            try { context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_EMAIL)) }
                            catch (_: ActivityNotFoundException) { mailUnavailable = true }
                            catch (_: SecurityException) { mailUnavailable = true }
                        } else submit()
                    }, Modifier.fillMaxWidth(), enabled = enabled, loading = form.busy || session.busy)
                }
                if (form.page in setOf(AccountPage.VERIFY, AccountPage.RESET_SENT)) {
                    TaxidoButton(if (remaining > 0) stringResource(R.string.auth_resend_countdown, remaining.toInt()) else stringResource(R.string.auth_resend), model::resend,
                        Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, enabled && remaining == 0L)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                if (form.page == AccountPage.LOGIN) {
                    TaxidoButton(stringResource(R.string.auth_create_account), { navigate(AccountPage.REGISTER) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, enabled)
                    TaxidoButton(stringResource(R.string.auth_forgot), { navigate(AccountPage.RESET_REQUEST) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled)
                } else if (form.page !in setOf(AccountPage.VERIFIED, AccountPage.RESET_SUCCESS)) {
                    if (form.page == AccountPage.VERIFY) TaxidoButton(stringResource(R.string.auth_change_email), { navigate(AccountPage.CHANGE_EMAIL) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled)
                    if (form.page == AccountPage.RESET_CONFIRM) TaxidoButton(stringResource(R.string.auth_new_link), { navigate(AccountPage.RESET_REQUEST) }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, enabled)
                    TaxidoButton(stringResource(if (form.page == AccountPage.CHANGE_EMAIL) R.string.auth_back_verification else R.string.auth_back_login), back, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled)
                }
            }
        }
    }
}

@Composable
private fun AccountPasswordField(label: Int, value: String, enabled: Boolean, error: Int?, newPassword: Boolean,
    change: (String) -> Unit, submit: () -> Unit, next: Boolean = false, focusRequester: FocusRequester? = null) {
    var visible by remember { mutableStateOf(false) }
    TaxidoTextField(value, change, stringResource(label), modifier = Modifier.semantics {
        contentType = if (newPassword) ContentType.NewPassword else ContentType.Password
    }, focusRequester = focusRequester, enabled = enabled, singleLine = true, error = error?.let { stringResource(it) },
        supportingText = if (newPassword && label != R.string.auth_confirm_password) stringResource(R.string.auth_password_help) else null,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (next) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onNext = { submit() }, onDone = { submit() }),
        trailingIcon = { PasswordVisibilityToggle(visible, enabled) { visible = !visible } })
}
