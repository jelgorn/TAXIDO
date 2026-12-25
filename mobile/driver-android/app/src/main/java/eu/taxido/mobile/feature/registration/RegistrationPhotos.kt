package eu.taxido.mobile.feature.registration

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The server refuses smaller photos; documents have to stay readable. */
private const val MIN_SIDE = 200
const val MAX_PHOTO_BYTES = 8 * 1024 * 1024

fun captureFile(context: Context) = File(File(context.cacheDir, "capture").apply { mkdirs() }, "photo.jpg")
fun captureUri(context: Context): Uri = FileProvider.getUriForFile(context, context.packageName + ".capture", captureFile(context))

/** An upright bitmap no longer than [maxSide], or null when the source is not a usable image. */
fun loadPhoto(context: Context, uri: Uri, maxSide: Int): Bitmap? = try {
    fun open() = requireNotNull(context.contentResolver.openInputStream(uri))
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    val longest = max(bounds.outWidth, bounds.outHeight)
    if (min(bounds.outWidth, bounds.outHeight) < MIN_SIDE) null else {
        var sample = 1
        while (longest / (sample * 2) >= maxSide) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = open().use { BitmapFactory.decodeStream(it, null, options) }
        // The re-encoded upload carries no EXIF, so the rotation has to be applied to the pixels here.
        val orientation = open().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
        decoded?.let { bitmap ->
            val matrix = orientationMatrix(orientation)
            val scale = min(1f, maxSide.toFloat() / max(bitmap.width, bitmap.height))
            matrix.postScale(scale, scale)
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }
    }
} catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }

private fun orientationMatrix(orientation: Int) = Matrix().apply {
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
    }
}

fun jpeg(bitmap: Bitmap): ByteArray? = ByteArrayOutputStream().let { output ->
    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)
    output.toByteArray().takeIf { it.isNotEmpty() && it.size <= MAX_PHOTO_BYTES }
}

/** The square of the source seen through a square [viewport] at zoom [scale] (1 fills it) and pan [x], [y]. */
data class CropArea(val left: Int, val top: Int, val side: Int)

fun cropArea(width: Int, height: Int, viewport: Float, scale: Float, x: Float, y: Float): CropArea {
    val total = viewport / min(width, height) * scale
    val side = (viewport / total).roundToInt().coerceIn(1, min(width, height))
    val left = (width / 2f - x / total - side / 2f).roundToInt().coerceIn(0, width - side)
    val top = (height / 2f - y / total - side / 2f).roundToInt().coerceIn(0, height - side)
    return CropArea(left, top, side)
}

/** Pan that keeps the viewport covered by the photo. */
fun clampPan(width: Int, height: Int, viewport: Float, scale: Float, x: Float, y: Float): Pair<Float, Float> {
    val total = viewport / min(width, height) * scale
    val limitX = max(0f, (width * total - viewport) / 2)
    val limitY = max(0f, (height * total - viewport) / 2)
    return x.coerceIn(-limitX, limitX) to y.coerceIn(-limitY, limitY)
}
