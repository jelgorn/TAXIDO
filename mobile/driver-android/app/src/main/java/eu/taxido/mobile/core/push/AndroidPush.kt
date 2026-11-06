package eu.taxido.mobile.core.push

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import eu.taxido.mobile.BuildConfig
import eu.taxido.mobile.R
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.SessionState
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.network.MobileHttpApi
import eu.taxido.mobile.core.security.AndroidAtomicBlob
import eu.taxido.mobile.core.security.AndroidSecretKeyProvider
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class PushOpenRequest(val signal: PushSignal, val accountId: UUID, val epoch: Long) {
    fun belongsTo(session: SessionState): Boolean =
        session.status == SessionStatus.AUTHENTICATED && session.epoch == epoch &&
            session.identity?.accountId == accountId && Role.DRIVER in session.identity.roles
}

class AndroidPush(private val context: Context, private val auth: AuthRepository, api: MobileHttpApi) {
    companion object { const val CHANNEL = "driver_offers_v1"; const val TAP = "eu.taxido.mobile.OFFER_NOTIFICATION" }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val registration = PushRegistration(auth, EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")),
        AndroidSecretKeyProvider("taxido.push.v1")), BuildConfig.APPLICATION_ID, BuildConfig.PUSH_ENVIRONMENT)
    private val mutable = MutableStateFlow(RegistrationStatus.NOT_CONFIGURED)
    val state = mutable.asStateFlow()
    private val mutableTap = MutableStateFlow<PushOpenRequest?>(null)
    val tap = mutableTap.asStateFlow()
    private val mutableSignal = MutableStateFlow<UUID?>(null)
    val foregroundSignal = mutableSignal.asStateFlow()
    private val inbox = PushInbox(AndroidAtomicBlob(File(context.noBackupFilesDir, "push-inbox.v1")))
    private val openInbox = PushOpenInbox(AndroidAtomicBlob(File(context.noBackupFilesDir, "push-open.v1")))
    @Volatile private var awaitingSession: Map<String, String>? = null
    private var synchronizing = false
    private var waitingFid: String? = null
    val configured: Boolean
    init {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Ponuky jázd", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Upozornenie na novú ponuku; jej platnosť vždy overí server."
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
        configured = try {
            val values = listOf(BuildConfig.PUSH_APPID, BuildConfig.PUSH_APIKEY, BuildConfig.PUSH_PROJECTID, BuildConfig.PUSH_SENDERID)
            if (values.all { it.isNotBlank() } && BuildConfig.PUSH_ENVIRONMENT in setOf("test", "staging", "production") &&
                !(BuildConfig.DEBUG && BuildConfig.PUSH_ENVIRONMENT == "production")) {
                if (FirebaseApp.getApps(context).isEmpty()) FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.PUSH_APPID).setApiKey(BuildConfig.PUSH_APIKEY)
                    .setProjectId(BuildConfig.PUSH_PROJECTID).setGcmSenderId(BuildConfig.PUSH_SENDERID).build())
                true
            } else false
        } catch (_: Exception) { false }
        auth.revokeDevice = { access, epoch ->
            cancelOffers(); mutableTap.value = null
            try {
                val installation = registration.installation()
                val registered = registration.hasRegistration()
                registration.clearContext()
                if (registered) api.request("DELETE", "/api/v1/drivers/me/devices/$installation", null, access, epoch)
                mutable.value = if (configured) RegistrationStatus.SIGNED_OUT else RegistrationStatus.NOT_CONFIGURED
            } catch (_: Exception) { mutable.value = RegistrationStatus.REVOCATION_UNCONFIRMED }
        }
        scope.launch {
            auth.state.collect { session ->
                mutableTap.value?.let { request ->
                    val current = auth.state.value
                    if (!request.belongsTo(current) &&
                        !(current.status == SessionStatus.REFRESHING && current.epoch == request.epoch))
                        consumed(request)
                }
                if (session.status == SessionStatus.AUTHENTICATED && session.identity?.roles?.contains(Role.DRIVER) == true) {
                    awaitingSession?.also { awaitingSession = null }?.let(::receive)
                    refresh()
                }
                else {
                    cancelOffers()
                    if (session.status !in setOf(SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING)) awaitingSession = null
                    mutable.update { if (it == RegistrationStatus.REVOCATION_UNCONFIRMED) it else if (configured) RegistrationStatus.SIGNED_OUT else RegistrationStatus.NOT_CONFIGURED }
                }
            }
        }
    }
    private fun cancelOffers() {
        notifications.activeNotifications.filter { it.notification.channelId == CHANNEL }
            .forEach { notifications.cancel(it.tag, it.id) }
    }
    fun allowed(): Boolean = (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        notifications.areNotificationsEnabled() && notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    fun refresh() {
        if (!configured) return
        if (auth.state.value.status != SessionStatus.AUTHENTICATED) return
        mutable.value = RegistrationStatus.PENDING
        FirebaseMessaging.getInstance().isAutoInitEnabled = allowed()
        FirebaseMessaging.getInstance().register().addOnFailureListener { mutable.value = RegistrationStatus.FAILED }
    }
    @Synchronized fun registered(installationId: String) {
        if (!configured) return
        waitingFid = installationId
        if (synchronizing) return
        synchronizing = true
        scope.launch {
            while (true) {
                val next = synchronized(this@AndroidPush) {
                    waitingFid.also { waitingFid = null; if (it == null) synchronizing = false }
                } ?: break
                try { registration.synchronize(next, allowed()); mutable.value = RegistrationStatus.REGISTERED }
                catch (_: Exception) { mutable.value = RegistrationStatus.FAILED }
            }
        }
    }
    /** Same bounded handler is invoked by the Firebase service and in-process instrumentation. */
    @Synchronized fun receive(data: Map<String, String>) {
        val signal = PushSignal.parse(data, BuildConfig.APPLICATION_ID, BuildConfig.PUSH_ENVIRONMENT, Instant.now()) ?: return
        if (!accepts(signal)) {
            if (auth.state.value.status in setOf(SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING)) {
                try { if (registration.matchesStoredContext(signal)) awaitingSession = data.toMap() } catch (_: Exception) { /* Fail closed. */ }
            }
            return
        }
        if (!inbox.record(signal, Instant.now())) return
        mutableSignal.value = signal.eventId
        if (!allowed()) return
        val intent = Intent(context, MainActivity::class.java).setAction("$TAP:${signal.eventId}")
            .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("eventId", signal.eventId.toString()).putExtra("offerId", signal.offerId.toString())
            .putExtra("contextId", signal.contextId.toString()).putExtra("expiresAt", signal.expiresAt.toString())
        val pending = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_offer_notification)
            .setContentTitle("Nová ponuka jazdy").setContentText("Otvorte aplikáciu a overte aktuálnu ponuku.")
            .setContentIntent(pending).setAutoCancel(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setTimeoutAfter(java.time.Duration.between(Instant.now(), signal.expiresAt).toMillis().coerceAtLeast(1)).build()
        try { notifications.notify(signal.eventId.toString(), 1, notification) } catch (_: SecurityException) { /* Permission changed concurrently. */ }
    }
    private fun accepts(signal: PushSignal): Boolean = try { registration.accepts(signal) } catch (_: Exception) { false }
    @Synchronized fun open(intent: Intent?): PushOpenInbox.Admission? {
        if (intent?.action?.startsWith("$TAP:") != true || intent.data != null) return null
        val signal = try {
            PushSignal(UUID.fromString(intent.getStringExtra("eventId")), UUID.fromString(intent.getStringExtra("offerId")),
                UUID.fromString(intent.getStringExtra("contextId")), Instant.parse(intent.getStringExtra("expiresAt")))
        } catch (_: Exception) { return null }
        if (intent.action != "$TAP:${signal.eventId}") return null
        intent.removeExtra("eventId"); intent.removeExtra("offerId"); intent.removeExtra("contextId"); intent.removeExtra("expiresAt")
        // A first tap within the post-TTL window still reads the authoritative offer state.
        val session = auth.state.value
        val accountId = session.identity?.accountId ?: return null
        val request = PushOpenRequest(signal, accountId, session.epoch)
        if (!request.belongsTo(session) || !accepts(signal) || !request.belongsTo(auth.state.value)) return null
        val result = openInbox.admit(signal, Instant.now())
        if (!request.belongsTo(auth.state.value)) return null
        if (result == PushOpenInbox.Admission.ADMITTED) mutableTap.value = request
        return result
    }
    fun isCurrent(request: PushOpenRequest): Boolean =
        mutableTap.value == request && accepts(request.signal) && request.belongsTo(auth.state.value)

    fun consumed(request: PushOpenRequest) { mutableTap.compareAndSet(request, null) }
}

// The locked AGP lint still checks legacy onNewToken; Messaging 26 uses onRegistered/FID.
@android.annotation.SuppressLint("MissingFirebaseInstanceTokenRefresh")
class DriverMessagingService : FirebaseMessagingService() {
    override fun onRegistered(installationId: String) { (application as TaxidoApplication).push?.registered(installationId) }
    override fun onMessageReceived(message: RemoteMessage) { (application as TaxidoApplication).push?.receive(message.data) }
}
