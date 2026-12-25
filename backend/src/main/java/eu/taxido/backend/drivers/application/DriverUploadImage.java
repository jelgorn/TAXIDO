package eu.taxido.backend.drivers.application;

import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.http.HttpStatus;

/**
 * Turns an untrusted upload into a new image made only of its pixels. Size, signature and dimensions are
 * checked before anything is decoded, so no archive, script, metadata or decompression bomb reaches storage.
 */
public final class DriverUploadImage {
    public static final int MAX_UPLOAD_BYTES = 8 * 1024 * 1024;
    static final int MIN_SIDE = 200, MAX_SIDE = 6000, MAX_PIXELS = 4096 * 3072, MAX_JPEG_SCANS = 64;
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    // Bounds the decoded pixel memory held by concurrent uploads.
    private static final Semaphore DECODERS = new Semaphore(2);

    private DriverUploadImage() { }

    /** Profile photos stay PNG for the existing customer image path; documents and vehicle photos are JPEG. */
    static byte[] reencode(byte[] bytes, String contentType, int maxSide, boolean png) {
        if (bytes == null || bytes.length == 0) throw invalid();
        if (bytes.length > MAX_UPLOAD_BYTES) throw tooLarge();
        String format = format(bytes);
        if (format == null || !("image/" + format).equals(contentType)) throw invalid();
        if (format.equals("jpeg") && scans(bytes) > MAX_JPEG_SCANS) throw invalid();
        boolean admitted = false;
        try {
            admitted = DECODERS.tryAcquire(10, TimeUnit.SECONDS);
            if (!admitted) throw busy();
            return decode(bytes, format, maxSide, png);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw busy();
        } finally {
            if (admitted) DECODERS.release();
        }
    }

    private static byte[] decode(byte[] bytes, String format, int maxSide, boolean png) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid();
            var reader = readers.next();
            try {
                if (!reader.getFormatName().toLowerCase(Locale.ROOT).equals(format)) throw invalid();
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (Math.min(width, height) < MIN_SIDE || Math.max(width, height) > MAX_SIDE
                        || (long) width * height > MAX_PIXELS) throw invalid();
                // A 16-bit PNG decodes to twice the memory of an ordinary photo of the same dimensions.
                if (format.equals("png") && (long) width * height * reader.getImageTypes(0).next().getColorModel().getPixelSize()
                        > MAX_PIXELS * 32L) throw invalid();
                BufferedImage source = reader.read(0);
                double scale = Math.min(1d, (double) maxSide / Math.max(width, height));
                var target = new BufferedImage(Math.max(1, (int) Math.round(width * scale)),
                        Math.max(1, (int) Math.round(height * scale)), BufferedImage.TYPE_INT_RGB);
                var graphics = target.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.setColor(Color.WHITE);
                    graphics.fillRect(0, 0, target.getWidth(), target.getHeight());
                    graphics.drawImage(source, 0, 0, target.getWidth(), target.getHeight(), null);
                } finally { graphics.dispose(); }
                return png ? png(target) : jpeg(target);
            } finally { reader.dispose(); }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException failure) {
            throw invalid();
        }
    }

    private static byte[] png(BufferedImage image) throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private static byte[] jpeg(BufferedImage image) throws IOException {
        var output = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (var stream = new MemoryCacheImageOutputStream(output)) {
            writer.setOutput(stream);
            var settings = writer.getDefaultWriteParam();
            settings.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            settings.setCompressionQuality(.85f);
            writer.write(null, new IIOImage(image, null, null), settings);
        } finally { writer.dispose(); }
        return output.toByteArray();
    }

    private static String format(byte[] bytes) {
        if (bytes.length > 3 && bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xD8 && bytes[2] == (byte) 0xFF) return "jpeg";
        if (bytes.length > 8 && Arrays.equals(bytes, 0, 8, PNG_SIGNATURE, 0, 8)) return "png";
        return null;
    }

    /** A progressive JPEG with thousands of scans costs far more CPU than its size suggests. */
    private static int scans(byte[] bytes) {
        int scans = 0;
        for (int i = 0; i + 1 < bytes.length; i++) if (bytes[i] == (byte) 0xFF && bytes[i + 1] == (byte) 0xDA) scans++;
        return scans;
    }

    static DriverException invalid() {
        return new DriverException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "A JPEG or PNG photo with valid dimensions is required.");
    }

    public static DriverException busy() {
        return new DriverException(HttpStatus.SERVICE_UNAVAILABLE, "UPLOAD_BUSY", "Try the upload again.");
    }

    public static DriverException tooLarge() {
        return new DriverException(HttpStatus.PAYLOAD_TOO_LARGE, "IMAGE_TOO_LARGE", "The photo is larger than 8 MB.");
    }
}
