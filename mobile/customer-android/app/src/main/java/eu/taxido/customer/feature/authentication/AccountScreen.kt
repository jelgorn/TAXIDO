package eu.taxido.customer.feature.authentication

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R
import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.core.ui.SupportContact
import eu.taxido.customer.core.ui.onBlur
import eu.taxido.customer.core.ui.rateLimitedText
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
    val origin = remember { arrayOf(form.page) }
    key(form.page) {
        val confirmationFocus = remember { FocusRequester() }
        // Only the new page enters, slightly from its side; two copies of a password form never exist at once.
        val still = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor == 0f
        val direction = remember { form.page.compareTo(origin[0]).coerceIn(-1, 1).also { origin[0] = form.page } }
        val entering = remember { Animatable(if (still || direction == 0) 1f else 0f) }
        LaunchedEffect(Unit) { entering.animateTo(1f, TaxidoMotionTokens.screenTween()) }
        val left = remember { mutableStateSetOf<String>() }
        val errors = form.visibleErrors(left)
        // After a rejected submit the first wrong field may be off screen; focus stays free, so the keyboard does not reopen.
        val firstError = remember { BringIntoViewRequester() }
        val rejected = listOf("email", "newEmail", "code", "password", "confirmation").firstOrNull { it in form.errors }
        LaunchedEffect(form.message) { if (form.message == R.string.auth_check_fields && rejected != null) firstError.bringIntoView() }
        @Composable fun field(name: String) = Modifier.onBlur { left += name }
            .then(if (name == rejected) Modifier.bringIntoViewRequester(firstError) else Modifier)
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = .4f + .6f * entering.value
            translationX = direction * (1f - entering.value) * 24.dp.toPx()
        }) {
        TaxidoFormLayout(stringResource(form.page.title()), stringResource(form.page.supporting()),
            entry = true) {
            TaxidoFormFeedback(session.logoutResult?.message())
            Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                if (form.page in setOf(AccountPage.LOGIN, AccountPage.REGISTER, AccountPage.RESET_REQUEST)) {
                    TaxidoTextField(form.email, { left -= "email"; model.email(it) }, stringResource(R.string.auth_email),
                        modifier = field("email").semantics { contentType = ContentType.EmailAddress }, enabled = enabled, singleLine = true,
                        error = errors["email"]?.let { stringResource(it) }, leadingIcon = TaxidoIcons.Email,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = if (form.page == AccountPage.RESET_REQUEST) ImeAction.Done else ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }, onDone = { submit() }))
                } else if (form.page in setOf(AccountPage.VERIFY, AccountPage.CHANGE_EMAIL, AccountPage.RESET_SENT)) {
                    Text(form.email, color = LocalTaxidoColors.current.foreground)
                }
                when (form.page) {
                    AccountPage.LOGIN, AccountPage.REGISTER -> AccountPasswordField(R.string.auth_password, form.password, enabled,
                        errors["password"], form.page == AccountPage.REGISTER, { left -= "password"; model.password(it) }, submit, field("password"))
                    AccountPage.VERIFY -> Column(field("code"), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                        VerificationScreen(form.code, enabled, { left -= "code"; model.code(it) }, errors["code"]?.let { stringResource(it) }, submit)
                    }
                    AccountPage.CHANGE_EMAIL -> {
                        TaxidoTextField(form.newEmail, { left -= "newEmail"; model.newEmail(it) }, stringResource(R.string.auth_new_email), field("newEmail"), enabled = enabled, singleLine = true,
                            error = errors["newEmail"]?.let { stringResource(it) }, leadingIcon = TaxidoIcons.Email,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }))
                        AccountPasswordField(R.string.auth_password, form.password, enabled, errors["password"], false,
                            { left -= "password"; model.password(it) }, submit, field("password"))
                    }
                    AccountPage.RESET_CONFIRM -> if (AccountValidation.resetToken(form.token)) {
                        AccountPasswordField(R.string.auth_new_password, form.password, enabled, errors["password"], true,
                            { left -= "password"; model.password(it) }, { confirmationFocus.requestFocus() }, field("password"), next = true)
                        AccountPasswordField(R.string.auth_confirm_password, form.confirmation, enabled, errors["confirmation"], true,
                            { left -= "confirmation"; model.confirmation(it) }, submit, field("confirmation"), focusRequester = confirmationFocus)
                    }
                    else -> Unit
                }
                val failure = form.failure ?: session.failure.takeIf { form.page == AccountPage.LOGIN }
                val retryAfter = if (form.failure != null) form.retryAfterMillis else session.retryAfterMillis
                val notice = if (form.message != null) form.message.takeIf { it != form.page.supporting() } else when (failure) {
                    null -> null
                    Failure.NETWORK -> R.string.auth_network_error
                    Failure.RATE_LIMITED -> R.string.auth_rate_error
                    Failure.UNAUTHORIZED -> R.string.auth_credentials_error
                    Failure.UNAVAILABLE -> R.string.auth_unavailable_error
                    else -> R.string.auth_service_error
                }
                TaxidoFormFeedback(notice?.let { if (it == R.string.auth_rate_error) rateLimitedText(retryAfter) else stringResource(it) }, if (form.message == null || form.failure != null || form.errors.isNotEmpty() ||
                    form.message == R.string.auth_invalid_link) TaxidoFeedbackTone.ERROR else TaxidoFeedbackTone.INFO)
                TaxidoFormFeedback(if (mailUnavailable) stringResource(R.string.auth_mail_unavailable) else null)
                if (form.page != AccountPage.RESET_CONFIRM || AccountValidation.resetToken(form.token)) {
                    TaxidoButton(stringResource(form.page.action()), {
                        if (form.page == AccountPage.RESET_SENT) {
                            try { context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_EMAIL)) }
                            catch (_: ActivityNotFoundException) { mailUnavailable = true }
                            catch (_: SecurityException) { mailUnavailable = true }
                        } else submit()
                    }, Modifier.fillMaxWidth(), enabled = enabled, loading = form.busy || session.busy,
                        loadingLabel = form.page.progress()?.let { stringResource(it) })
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
                // Support stays reachable when signing in, registering or recovering does not work.
                SupportContact()
            }
        }
        }
    }
}

@Composable
private fun AccountPasswordField(label: Int, value: String, enabled: Boolean, error: Int?, newPassword: Boolean,
    change: (String) -> Unit, submit: () -> Unit, modifier: Modifier, next: Boolean = false, focusRequester: FocusRequester? = null) {
    var visible by remember { mutableStateOf(false) }
    TaxidoTextField(value, change, stringResource(label), modifier = modifier.semantics {
        contentType = if (newPassword) ContentType.NewPassword else ContentType.Password
    }, focusRequester = focusRequester, enabled = enabled, singleLine = true, error = error?.let { stringResource(it) }, leadingIcon = TaxidoIcons.Password,
        supportingText = if (newPassword && label != R.string.auth_confirm_password) stringResource(R.string.auth_password_help) else null,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (next) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onNext = { submit() }, onDone = { submit() }),
        trailingIcon = { PasswordVisibilityToggle(visible, enabled) { visible = !visible } })
}
