package eu.taxido.customer.core.push

import eu.taxido.customer.core.ui.design.TaxidoIcons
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
import eu.taxido.customer.BuildConfig
import eu.taxido.customer.R
import eu.taxido.customer.app.CustomerApplication
import eu.taxido.customer.app.MainActivity
import eu.taxido.customer.app.customerAccess
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.MobileHttpApi
import eu.taxido.customer.core.network.parseContractObject
import eu.taxido.customer.core.security.AndroidAtomicBlob
import eu.taxido.customer.core.security.AndroidSecretKeyProvider
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

internal enum class PushPermission { PERMISSION_REQUIRED, CHANNEL_BLOCKED, APP_BLOCKED, ALLOWED }
internal enum class PushRegistration { OFF, AVAILABLE, SYNCING, REGISTERED, UNAVAILABLE }

internal fun validatePushRegistration(body: String) {
    val result = parseContractObject(body)
    val registrationId = result.getValue("registrationId").jsonPrimitive
    require(registrationId.isString && UUID.fromString(registrationId.content).toString() == registrationId.content)
    require(result.getValue("generation").jsonPrimitive.let { !it.isString && it.long > 0 })
    require(result.getValue("active").jsonPrimitive.let { !it.isString && it.boolean })
}

internal class AndroidPush(private val context: Context, private val auth: AuthRepository, api: MobileHttpApi) {
    companion object {
        const val CHANNEL = "customer_ride_updates_v1"
        const val TAP = "eu.taxido.customer.RIDE_NOTIFICATION:"
    }
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val binding = PushBindingStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "customer-push.v1")),
        AndroidSecretKeyProvider("taxido.customer.push.v1"))
    private val watermarks = PushWatermarks(AndroidAtomicBlob(File(context.noBackupFilesDir, "customer-push-markers.v1")))
    private val guard = Any()
    private val pending = ArrayDeque<PushSignal>(16)
    private var lastEpoch: Long? = null
    private var deferredFid: String? = null
    private var sdkRegistering = false
    private val sync = Channel<String>(Channel.CONFLATED)
    private val permissionState = MutableStateFlow(PushPermission.APP_BLOCKED)
    val permission = permissionState.asStateFlow()
    private val registrationState = MutableStateFlow(PushRegistration.OFF)
    val state = registrationState.asStateFlow()
    private val hints = MutableSharedFlow<UUID>(extraBufferCapacity = 8)
    val foreground = hints.asSharedFlow()
    private val controlled = BuildConfig.DEBUG && BuildConfig.CONTROLLED_PUSH && BuildConfig.PUSH_ENVIRONMENT == "test" &&
        runCatching { java.net.URI(BuildConfig.API_BASE_URL).host in setOf("localhost", "127.0.0.1", "10.0.2.2") }.getOrDefault(false)
    private val configured: Boolean

    init {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Aktualizácie jázd", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Upozornenia na zmeny jazdy a platby"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
        permissionState.value = readPermission()
        configured = !controlled && configureFirebase()
        registrationState.value = if (configured || controlled) PushRegistration.AVAILABLE else PushRegistration.OFF
        auth.revokePushDevice = { access, epoch ->
            val old = withContext(Dispatchers.IO) { synchronized(guard) { clearBinding() } }
            if (access != null && old?.account != null) {
                withTimeoutOrNull(2000) {
                    try { api.request("DELETE", path(old.installation), null, access, epoch) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Refresh-family logout still owns revocation. */ }
                }
            }
        }
        scope.launch { for (fid in sync) synchronize(fid) }
        scope.launch {
            auth.state.collect { session ->
                val firstInEpoch = synchronized(guard) {
                    if (session.customerAccess()) {
                        val changed = lastEpoch != session.epoch
                        val stored = storedBinding()
                        if (stored?.account != null && (stored.account != session.identity?.accountId ||
                                lastEpoch != null && changed)) {
                            deferredFid = null
                            clearBinding()
                        }
                        lastEpoch = session.epoch
                        deferredFid?.let { sync.trySend(it) }
                        deferredFid = null
                        val queued = pending.toList()
                        pending.clear()
                        queued.forEach(::receive)
                        changed || (stored?.account != null && stored.enabled != (readPermission() == PushPermission.ALLOWED))
                    } else {
                        if (session.status != SessionStatus.BOOTSTRAPPING && !session.status.keepsOwner) {
                            deferredFid = null
                            if (session.status == SessionStatus.LOGGING_OUT) clearNotifications() else clearBinding()
                        }
                        false
                    }
                }
                if (firstInEpoch) refresh()
            }
        }
    }

    private fun configureFirebase(): Boolean = runCatching {
        val app = BuildConfig.PUSH_APPID
        val project = BuildConfig.PUSH_PROJECTID
        val sender = BuildConfig.PUSH_SENDERID
        val key = BuildConfig.PUSH_APIKEY
        if (!sender.matches(Regex("[0-9]+")) || !app.matches(Regex("1:$sender:android:[a-f0-9]+")) ||
            !project.matches(Regex("[a-z][a-z0-9-]{4,62}")) || !key.matches(Regex("[A-Za-z0-9_-]{20,200}")) ||
            BuildConfig.PUSH_ENVIRONMENT !in setOf("test", "staging", "production") ||
            BuildConfig.DEBUG && BuildConfig.PUSH_ENVIRONMENT == "production") return false
        val options = FirebaseOptions.Builder().setApplicationId(app).setProjectId(project).setGcmSenderId(sender).setApiKey(key).build()
        val existing = FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
        if (existing != null) existing.options == options
        else { FirebaseApp.initializeApp(context, options); true }
    }.getOrDefault(false)

    private fun readPermission(): PushPermission = when {
        Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
            PushPermission.PERMISSION_REQUIRED
        !manager.areNotificationsEnabled() -> PushPermission.APP_BLOCKED
        manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE -> PushPermission.CHANNEL_BLOCKED
        else -> PushPermission.ALLOWED
    }

    fun refresh() {
        val current = readPermission()
        permissionState.value = current
        if (current != PushPermission.ALLOWED) clearNotifications()
        if ((!configured && !controlled) || !auth.state.value.customerAccess()) return
        if (current != PushPermission.ALLOWED) {
            scope.launch {
                val prior = storedBinding()
                if (prior != null && (prior.enabled || prior.context == null)) prior.fid?.let { sync.trySend(it) }
            }
        } else if (configured) synchronized(guard) {
            if (sdkRegistering) return
            sdkRegistering = true
            registrationState.value = PushRegistration.SYNCING
            FirebaseMessaging.getInstance().register().addOnCompleteListener { task ->
                synchronized(guard) { sdkRegistering = false }
                if (!task.isSuccessful) registrationState.value = PushRegistration.UNAVAILABLE
            }
        }
    }

    fun registered(fid: String) {
        if ((configured || controlled) && fid.matches(Regex("[A-Za-z0-9_-]{22}"))) sync.trySend(fid)
    }

    private suspend fun synchronize(fid: String) {
        val session = synchronized(guard) {
            val current = auth.state.value
            if (!current.customerAccess()) {
                if (current.status == SessionStatus.BOOTSTRAPPING || current.status.keepsOwner) deferredFid = fid
                return
            }
            current
        }
        val account = session.identity?.accountId ?: return
        try {
            val old = binding.read()
            val enabled = readPermission() == PushPermission.ALLOWED
            val same = old.account == account && old.fid == fid && old.enabled == enabled
            if (!enabled && old.account != account) return
            val contextId = old.context?.takeIf { same } ?: UUID.randomUUID()
            if (!same) synchronized(guard) {
                if (auth.state.value.epoch != session.epoch) return
                clearBinding()
                binding.save(PushBinding(old.installation, old.proof, account, fid = fid))
            }
            registrationState.value = PushRegistration.SYNCING
            val body = buildJsonObject {
                put("applicationId", BuildConfig.APPLICATION_ID); put("environment", BuildConfig.PUSH_ENVIRONMENT)
                put("contextId", contextId.toString()); put("firebaseInstallationId", fid)
                put("notificationsEnabled", enabled); put("installationSecret", old.proof)
            }.toString()
            validatePushRegistration(auth.request("PUT", path(old.installation), body, session.epoch))
            synchronized(guard) {
                val live = auth.state.value
                if (!live.customerAccess() || session.epoch != live.epoch || account != live.identity?.accountId) return
                binding.save(PushBinding(old.installation, old.proof, account, contextId, fid, enabled))
                registrationState.value = PushRegistration.REGISTERED
            }
            if (enabled != (readPermission() == PushPermission.ALLOWED)) sync.trySend(fid)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            synchronized(guard) {
                val current = auth.state.value
                if (session.epoch == current.epoch) {
                    if (current.status.keepsOwner && deferredFid == null) deferredFid = fid
                    registrationState.value = PushRegistration.UNAVAILABLE
                }
            }
        }
    }

    private fun path(id: UUID) = "/api/v1/customers/me/devices/$id"
    private fun storedBinding(): PushBinding? = runCatching { binding.existing() }.getOrNull()
    private fun clearBinding(): PushBinding? {
        pending.clear()
        clearNotifications()
        val old = storedBinding()
        if (old?.account != null) runCatching { binding.save(old.withoutContext()) }
        runCatching(watermarks::clear)
        registrationState.value = if (configured || controlled) PushRegistration.AVAILABLE else PushRegistration.OFF
        return old
    }
    private fun clearNotifications() {
        manager.activeNotifications.filter { it.notification.channelId == CHANNEL }.forEach { manager.cancel(it.tag, it.id) }
    }

    fun receive(data: Map<String, String>) {
        val signal = PushSignal.parse(data, BuildConfig.APPLICATION_ID, BuildConfig.PUSH_ENVIRONMENT, Instant.now()) ?: return
        synchronized(guard) { receive(signal) }
    }
    private fun receive(signal: PushSignal) {
        val current = auth.state.value
        val stored = storedBinding() ?: return
        if (stored.context != signal.context || !stored.enabled || signal.expires <= Instant.now()) return
        if (!current.customerAccess()) {
            if ((current.status == SessionStatus.BOOTSTRAPPING || current.status.keepsOwner) && pending.size < 16) pending.addLast(signal)
            return
        }
        if (stored.account != current.identity?.accountId || !runCatching { watermarks.record(signal, Instant.now()) }.getOrDefault(false)) return
        hints.tryEmit(signal.booking)
        if (readPermission() != PushPermission.ALLOWED) return
        val intent = Intent(context, MainActivity::class.java).setAction(TAP + signal.event)
            .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("booking", signal.booking.toString()).putExtra("context", signal.context.toString())
            .putExtra("type", signal.type.name).putExtra("expires", signal.expires.toString())
        val tap = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        val notification = Notification.Builder(context, CHANNEL).setSmallIcon(TaxidoIcons.NotificationStatusBar)
            .setContentTitle(context.getString(R.string.ride_push_title)).setContentText(context.getString(R.string.ride_push_body))
            .setContentIntent(tap).setAutoCancel(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setTimeoutAfter(Duration.between(Instant.now(), signal.expires).toMillis().coerceAtLeast(1)).build()
        try { manager.notify(signal.booking.toString(), 1, notification) }
        catch (_: SecurityException) { /* Permission can change between the check and post. */ }
    }

    fun tapSignal(intent: Intent): PushSignal? {
        if (intent.data != null || intent.action?.startsWith(TAP) != true) return null
        return PushSignal.parse(mapOf(
            "eventId" to intent.action.orEmpty().removePrefix(TAP), "bookingId" to intent.getStringExtra("booking").orEmpty(),
            "contextId" to intent.getStringExtra("context").orEmpty(), "eventType" to intent.getStringExtra("type").orEmpty(),
            "expiresAt" to intent.getStringExtra("expires").orEmpty(), "version" to "1",
            "applicationId" to BuildConfig.APPLICATION_ID, "environment" to BuildConfig.PUSH_ENVIRONMENT,
        ), BuildConfig.APPLICATION_ID, BuildConfig.PUSH_ENVIRONMENT, Instant.now())
    }

    fun claimTap(signal: PushSignal, epoch: Long, account: UUID): Boolean = synchronized(guard) {
        matches(signal, epoch, account) && runCatching { watermarks.claim(signal, Instant.now()) }.getOrDefault(false)
    }

    fun matches(signal: PushSignal, epoch: Long, account: UUID): Boolean {
        val live = auth.state.value
        if (!live.customerAccess() || live.epoch != epoch || live.identity?.accountId != account) return false
        val current = storedBinding()
        return current?.account == account && current.context == signal.context && current.enabled &&
            readPermission() == PushPermission.ALLOWED && signal.expires > Instant.now()
    }
}

@android.annotation.SuppressLint("MissingFirebaseInstanceTokenRefresh")
class CustomerMessagingService : FirebaseMessagingService() {
    override fun onRegistered(installationId: String) { (application as CustomerApplication).push?.registered(installationId) }
    override fun onMessageReceived(message: RemoteMessage) { (application as CustomerApplication).push?.receive(message.data) }
}
