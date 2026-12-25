package jodoo.core.ir;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-JDK image auto-resize for {@code ir.attachment} binary payloads.
 *
 * <p>Images larger than {@link #MAX_DIMENSION} on either axis are downscaled with
 * aspect ratio preserved and re-encoded in their original format; checksum, file
 * size and filestore path are then derived from the resized bytes. Decompression
 * bombs, unsupported formats and encoding failures leave the original bytes
 * untouched rather than throwing.</p>
 */
public final class AttachmentImageProcessor {
    public static final int MAX_DIMENSION = 1920;
    public static final int MAX_PIXELS = 4_000_000;
    public static final int MAX_INPUT_BYTES = 16 * 1024 * 1024;

    private static final Map<String, String> FORMATS = Map.of(
            "image/png", "png",
            "image/jpeg", "jpeg",
            "image/gif", "gif",
            "image/bmp", "bmp");

    public record Processed(byte[] bytes, int width, int height) {}

    private AttachmentImageProcessor() {}

    /** Returns resized bytes and dimensions, or the original bytes with (0, 0) for non-images. */
    public static Processed process(byte[] bytes, String mimetype) {
        if (bytes == null || bytes.length == 0) return new Processed(bytes, 0, 0);
        String format = mimetype == null ? null : FORMATS.get(mimetype.toLowerCase(Locale.ROOT));
        if (format == null || bytes.length > MAX_INPUT_BYTES) return new Processed(bytes, 0, 0);
        int[] size = readDimensions(bytes);
        if (size == null || (long) size[0] * size[1] > MAX_PIXELS)
            return new Processed(bytes, 0, 0);
        int width = size[0], height = size[1];
        if (width <= MAX_DIMENSION && height <= MAX_DIMENSION)
            return new Processed(bytes, width, height);
        double scale = Math.min((double) MAX_DIMENSION / width, (double) MAX_DIMENSION / height);
        int targetW = Math.max(1, (int) Math.round(width * scale));
        int targetH = Math.max(1, (int) Math.round(height * scale));
        BufferedImage source = readImage(bytes);
        if (source == null) return new Processed(bytes, 0, 0);
        boolean alpha = "png".equals(format) || "gif".equals(format);
        BufferedImage scaled = new BufferedImage(targetW, targetH,
                alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scaled.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(source, 0, 0, targetW, targetH, null);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(scaled, format, out)) return new Processed(bytes, 0, 0);
        } catch (Exception e) {
            return new Processed(bytes, 0, 0);
        }
        byte[] resized = out.toByteArray();
        return new Processed(resized, targetW, targetH);
    }

    /** Returns {width, height} of an image payload, or null when it is not a readable image. */
    public static int[] dimensions(byte[] bytes, String mimetype) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_INPUT_BYTES) return null;
        String format = mimetype == null ? null : FORMATS.get(mimetype.toLowerCase(Locale.ROOT));
        return format == null ? null : readDimensions(bytes);
    }

    /** Reads image dimensions from the header without decoding the full pixel buffer. */
    private static int[] readDimensions(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (in == null) return null;
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                return w > 0 && h > 0 ? new int[] { w, h } : null;
            } finally {
                reader.dispose();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static BufferedImage readImage(byte[] bytes) {
        try { return ImageIO.read(new ByteArrayInputStream(bytes)); }
        catch (Exception e) { return null; }
    }
}
