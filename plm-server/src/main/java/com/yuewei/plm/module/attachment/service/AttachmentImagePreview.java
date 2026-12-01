package com.yuewei.plm.module.attachment.service;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.StringUtils;

/** Creates bounded display images after the normal attachment permission check. */
public final class AttachmentImagePreview {
    public enum Variant {
        THUMBNAIL(480, 24 * 1024, 0.78f),
        DISPLAY(1600, 96 * 1024, 0.86f);

        private final int edge;
        private final int compactBytes;
        private final float jpegQuality;

        Variant(int edge, int compactBytes, float jpegQuality) {
            this.edge = edge;
            this.compactBytes = compactBytes;
            this.jpegQuality = jpegQuality;
        }
    }

    private static final String JPEG = "image/jpeg";
    private static final String PNG = "image/png";
    private static final String JPEG_METADATA = "javax_imageio_jpeg_image_1.0";
    private static final byte[] EXIF = {'E', 'x', 'i', 'f', 0, 0};
    private static final int CACHE_BYTES = 24 * 1024 * 1024;
    private static final int CACHE_ENTRIES = 512;
    private static final Rendition ORIGINAL = new Rendition(null, new byte[0]);

    private final Map<ImageKey, Rendition> cache = new LinkedHashMap<>(64, 0.75f, true);
    private final Semaphore encoders = new Semaphore(2, true);
    private long cachedBytes;

    public AttachmentDownloadResource render(AttachmentDownloadResource source, Variant variant) {
        if (variant == null || (!JPEG.equals(source.contentType()) && !PNG.equals(source.contentType()))
            || !source.resource().isFile()) {
            return source;
        }
        try {
            Path path = source.resource().getFile().toPath();
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            ImageKey key = new ImageKey(path, attrs.size(), attrs.lastModifiedTime(), source.contentType(), variant);
            Rendition result = rendition(key);
            if (result == ORIGINAL) {
                return source;
            }
            String filename = result.contentType.equals(source.contentType()) ? source.fileName()
                : StringUtils.stripFilenameExtension(source.fileName()) + ".jpg";
            return new AttachmentDownloadResource(filename, result.contentType, new ByteArrayResource(result.bytes));
        } catch (IOException | IllegalArgumentException ignored) {
            return source;
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return source;
        }
    }

    private Rendition rendition(ImageKey key) throws IOException, InterruptedException {
        Rendition cached = getCached(key);
        if (cached != null) {
            return cached;
        }
        if (!encoders.tryAcquire(2, TimeUnit.SECONDS)) {
            return ORIGINAL;
        }
        try {
            cached = getCached(key);
            if (cached != null) {
                return cached;
            }
            Rendition result = encode(key);
            remember(key, result);
            return result;
        } finally {
            encoders.release();
        }
    }

    private synchronized Rendition getCached(ImageKey key) {
        return cache.get(key);
    }

    private synchronized void remember(ImageKey key, Rendition value) {
        Rendition previous = cache.put(key, value);
        cachedBytes += value.bytes.length - (previous == null ? 0 : previous.bytes.length);
        var oldest = cache.values().iterator();
        while (cache.size() > CACHE_ENTRIES || cachedBytes > CACHE_BYTES) {
            cachedBytes -= oldest.next().bytes.length;
            oldest.remove();
        }
    }

    private static Rendition encode(ImageKey key) throws IOException {
        try (var input = new FileImageInputStream(key.path.toFile())) {
            boolean jpeg = JPEG.equals(key.contentType);
            byte[] exif = jpeg ? readJpegExif(input) : null;
            if (!jpeg && pngNeedsOriginal(input)) {
                return ORIGINAL;
            }
            input.seek(0);
            String format = jpeg ? "JPEG" : "PNG";
            ImageReader reader = ImageIO.getImageReadersByFormatName(format).next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                int longest = Math.max(width, height);
                Variant variant = key.variant;
                if (longest > 32_768 || (long) width * height > 64_000_000L
                    || (longest <= variant.edge && key.bytes <= variant.compactBytes)) {
                    return ORIGINAL;
                }
                int subsample = Math.max(1, longest / variant.edge);
                var params = reader.getDefaultReadParam();
                params.setSourceSubsampling(subsample, subsample, 0, 0);
                BufferedImage decoded = reader.read(0, params);
                BufferedImage scaled = resize(decoded, width, height, variant.edge);
                String contentType = scaled.getColorModel().hasAlpha() ? PNG : JPEG;
                byte[] bytes = write(scaled, contentType, variant.jpegQuality, exif);
                return bytes.length < key.bytes ? new Rendition(contentType, bytes) : ORIGINAL;
            } finally {
                reader.dispose();
            }
        }
    }

    private static BufferedImage resize(BufferedImage source, int width, int height, int edge) {
        double scale = Math.min(1.0, (double) edge / Math.max(width, height));
        int targetWidth = Math.max(1, (int) Math.round(width * scale));
        int targetHeight = Math.max(1, (int) Math.round(height * scale));
        int type = source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage scaled = new BufferedImage(targetWidth, targetHeight, type);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
        } finally {
            graphics.dispose();
        }
        return scaled;
    }

    private static byte[] readJpegExif(FileImageInputStream input) throws IOException {
        // Read APP1 in marker order, including phone JPEGs without a JFIF header.
        if (input.readUnsignedShort() != 0xffd8) {
            return null;
        }
        long limit = Math.min(input.length(), 1024 * 1024);
        while (input.getStreamPosition() < limit && input.readUnsignedByte() == 0xff) {
            int marker = input.readUnsignedByte();
            while (marker == 0xff && input.getStreamPosition() < limit) {
                marker = input.readUnsignedByte();
            }
            if (marker == 0xda || marker == 0xd9) {
                return null;
            }
            int length = input.readUnsignedShort() - 2;
            long end = input.getStreamPosition() + length;
            if (length < 0 || end > limit) {
                throw new IOException("Invalid or oversized JPEG header");
            }
            if (marker == 0xe1 && length >= EXIF.length) {
                byte[] bytes = new byte[length];
                input.readFully(bytes);
                if (Arrays.equals(bytes, 0, EXIF.length, EXIF, 0, EXIF.length)) {
                    return bytes;
                }
            } else {
                input.seek(end);
            }
        }
        throw new IOException("Incomplete JPEG header");
    }

    private static boolean pngNeedsOriginal(FileImageInputStream input) throws IOException {
        if (input.readLong() != 0x89504e470d0a1a0aL) {
            return true;
        }
        long length = input.length();
        for (int chunk = 0; chunk < 4096 && input.getStreamPosition() + 12 <= length; chunk++) {
            long dataLength = input.readUnsignedInt();
            int marker = input.readInt();
            switch (marker) {
                case 0x6163544c, 0x65584966: // acTL (animation), eXIf (camera metadata)
                    return true;
                case 0x49454e44: // IEND
                    return false;
                default:
                    input.seek(input.getStreamPosition() + dataLength + 4);
            }
        }
        return true;
    }

    private static byte[] write(BufferedImage image, String contentType, float quality, byte[] exif) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName(JPEG.equals(contentType) ? "JPEG" : "PNG").next();
        var bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            var params = writer.getDefaultWriteParam();
            IIOMetadata metadata = null;
            if (JPEG.equals(contentType)) {
                params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                params.setCompressionQuality(quality);
                if (exif != null) {
                    // Keep camera orientation for the browser when recompressing a JPEG.
                    metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), params);
                    var tree = (IIOMetadataNode) metadata.getAsTree(JPEG_METADATA);
                    var marker = new IIOMetadataNode("unknown");
                    marker.setAttribute("MarkerTag", "225");
                    marker.setUserObject(exif);
                    tree.getElementsByTagName("markerSequence").item(0).appendChild(marker);
                    metadata.setFromTree(JPEG_METADATA, tree);
                }
            }
            writer.write(null, new IIOImage(image, null, metadata), params);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private record ImageKey(Path path, long bytes, FileTime modified, String contentType, Variant variant) {
    }

    private record Rendition(String contentType, byte[] bytes) {
    }
}
