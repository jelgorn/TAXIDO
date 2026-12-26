package eu.taxido.mobile.feature.registration

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One required photo: preview, camera or gallery, progress, and retry of a failed upload without picking again. */
@Composable
internal fun PhotoSlot(flow: RegistrationFlowState, kind: PhotoKind, label: String, maxSide: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember(kind) { mutableStateOf<ByteArray?>(null) }
    var uploading by remember(kind) { mutableStateOf(false) }
    // Written by the transport thread, so a late report must not decide whether an upload is running.
    var progress by remember(kind) { mutableFloatStateOf(0f) }
    var error by remember(kind) { mutableStateOf<String?>(null) }
    var preview by remember(kind) { mutableStateOf<Bitmap?>(null) }
    var cropping by remember(kind) { mutableStateOf<Bitmap?>(null) }
    val stored = flow.registration?.files?.get(kind)
    LaunchedEffect(stored) {
        if (stored != null && preview == null) preview = withContext(Dispatchers.IO) { flow.image(kind) }
    }
    fun upload(bytes: ByteArray) {
        if (uploading) return
        pending = bytes; error = null; progress = 0f; uploading = true
        scope.launch {
            try {
                flow.upload(kind, bytes) { progress = it }
                preview = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                pending = null
            } catch (failed: AuthException) {
                error = photoError(failed.failure)
                if (failed.failure == Failure.BAD_REQUEST) pending = null
            } finally { uploading = false }
        }
    }
    fun picked(uri: android.net.Uri) {
        error = null
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) { loadPhoto(context, uri, maxSide).also { captureFile(context).delete() } }
            when {
                bitmap == null -> error = "Túto fotografiu nemožno použiť. Vyberte inú (JPEG alebo PNG, aspoň 200 × 200 bodov)."
                kind == PhotoKind.PROFILE -> cropping = bitmap
                else -> withContext(Dispatchers.Default) { jpeg(bitmap) }?.let(::upload)
                    ?: run { error = "Fotografia je príliš veľká." }
            }
        }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(::picked) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) picked(captureUri(context)) else captureFile(context).delete()
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DriverText(label, 14, true)
        val shape = RoundedCornerShape(12.dp)
        Box(Modifier.fillMaxWidth().aspectRatio(if (kind == PhotoKind.PROFILE) 1.6f else 1.7f)
            .background(DriverStyle.raised, shape).border(1.dp, DriverStyle.border, shape).padding(1.dp),
            contentAlignment = Alignment.Center) {
            preview?.let {
                Image(it.asImageBitmap(), "Náhľad: $label", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } ?: DriverText(if (stored != null) "Nahraté" else "Zatiaľ nenahraté", 14, color = DriverStyle.muted)
        }
        if (uploading) {
            LinearProgressIndicator({ progress }, Modifier.fillMaxWidth().semantics { contentDescription = "Nahrávanie: $label" },
                color = DriverStyle.accent, trackColor = DriverStyle.border, drawStopIndicator = {})
        }
        if (!uploading && stored != null && pending == null) DriverText("Nahraté", 13, color = DriverStyle.muted)
        error?.let {
            DriverFeedback("server", it)
            pending?.let { bytes -> DriverTextButton("Skúsiť nahrať znova", { upload(bytes) }, color = DriverStyle.accent) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DriverTextButton("Odfotiť", {
                try { camera.launch(captureUri(context)) }
                catch (_: android.content.ActivityNotFoundException) { error = "Na zariadení nie je fotoaparát. Vyberte fotografiu z galérie." }
            }, color = DriverStyle.accent, enabled = !uploading)
            DriverTextButton("Vybrať z galérie", {
                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }, color = DriverStyle.accent, enabled = !uploading)
        }
    }
    cropping?.let { bitmap ->
        CropDialog(bitmap, { cropping = null }) { square ->
            cropping = null
            jpeg(square)?.let(::upload)
        }
    }
}

/** Square crop with pinch or slider zoom; the circle shows what the customer will see. */
@Composable
private fun CropDialog(bitmap: Bitmap, cancel: () -> Unit, confirm: (Bitmap) -> Unit) {
    var viewport by remember { mutableFloatStateOf(0f) }
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var x by remember(bitmap) { mutableFloatStateOf(0f) }
    var y by remember(bitmap) { mutableFloatStateOf(0f) }
    fun move(dx: Float, dy: Float, zoom: Float) {
        scale = (scale * zoom).coerceIn(1f, 4f)
        val (nx, ny) = clampPan(bitmap.width, bitmap.height, viewport, scale, x + dx, y + dy)
        x = nx; y = ny
    }
    BackHandler(onBack = cancel)
    androidx.compose.ui.window.Dialog(cancel, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(DriverStyle.background).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            DriverHeading("Upravte výrez", 22, heavy = true)
            val image = remember(bitmap) { bitmap.asImageBitmap() }
            Canvas(Modifier.widthIn(max = 400.dp).fillMaxWidth().aspectRatio(1f).align(Alignment.CenterHorizontally).clipToBounds()
                .onSizeChanged { viewport = it.width.toFloat() }
                .pointerInput(bitmap) { detectTransformGestures { _, pan, zoom, _ -> move(pan.x, pan.y, zoom) } }
                .semantics { contentDescription = "Výrez profilovej fotografie" }) {
                val total = size.width / minOf(bitmap.width, bitmap.height) * scale
                val width = bitmap.width * total
                val height = bitmap.height * total
                drawImage(image, srcSize = IntSize(bitmap.width, bitmap.height),
                    dstOffset = IntOffset(((size.width - width) / 2 + x).roundToInt(), ((size.height - height) / 2 + y).roundToInt()),
                    dstSize = IntSize(width.roundToInt(), height.roundToInt()))
                // Dim everything outside the circle.
                val outside = androidx.compose.ui.graphics.Path().apply {
                    fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                    addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                    addOval(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                }
                drawPath(outside, Color.Black.copy(alpha = .55f))
            }
            Slider(scale, { move(0f, 0f, it / scale) }, Modifier.semantics { contentDescription = "Priblíženie" }, valueRange = 1f..4f,
                colors = SliderDefaults.colors(thumbColor = DriverStyle.accent, activeTrackColor = DriverStyle.accent))
            DriverButton("Použiť fotografiu", {
                val area = cropArea(bitmap.width, bitmap.height, viewport.coerceAtLeast(1f), scale, x, y)
                confirm(Bitmap.createBitmap(bitmap, area.left, area.top, area.side, area.side))
            })
            DriverTextButton("Zrušiť", cancel, Modifier.fillMaxWidth())
        }
    }
}
