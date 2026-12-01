package com.yuewei.plm.module.attachment.service;

import static com.yuewei.plm.module.attachment.service.AttachmentImagePreview.Variant.DISPLAY;
import static com.yuewei.plm.module.attachment.service.AttachmentImagePreview.Variant.THUMBNAIL;
import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Random;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.FileSystemResource;

class AttachmentImagePreviewTest {
    @TempDir
    Path directory;

    private final AttachmentImagePreview previews = new AttachmentImagePreview();

    @Test
    void compressesAnOpaquePngAtBothSizesAndLeavesTheOriginalAvailable() throws Exception {
        Path path = writeNoise("sample.png", 2000, 1000, BufferedImage.TYPE_INT_RGB);
        byte[] originalBytes = Files.readAllBytes(path);
        var original = attachment(path, "image/png");

        var thumbnail = previews.render(original, THUMBNAIL);
        var display = previews.render(original, DISPLAY);

        assertThat(thumbnail.fileName()).isEqualTo("sample.jpg");
        assertThat(thumbnail.contentType()).isEqualTo("image/jpeg");
        assertThat(thumbnail.resource().contentLength()).isLessThan(display.resource().contentLength());
        assertThat(display.resource().contentLength()).isLessThan(originalBytes.length);
        assertDimensions(thumbnail, 480, 240);
        assertDimensions(display, 1600, 800);
        assertThat(previews.render(original, null)).isSameAs(original);
        assertThat(Files.readAllBytes(path)).isEqualTo(originalBytes);
    }

    @Test
    void preservesIndexedPngTransparency() throws Exception {
        byte[] colors = new byte[256];
        new Random(2).nextBytes(colors);
        var palette = new IndexColorModel(8, 256, colors, colors, colors, 0);
        var image = new BufferedImage(1200, 800, BufferedImage.TYPE_BYTE_INDEXED, palette);
        var random = new Random(7);
        for (int y = 100; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.getRaster().setSample(x, y, 0, 1 + random.nextInt(255));
            }
        }
        Path path = directory.resolve("palette.png");
        ImageIO.write(image, "PNG", path.toFile());
        var thumbnail = previews.render(attachment(path, "image/png"), THUMBNAIL);

        assertThat(thumbnail.contentType()).isEqualTo("image/png");
        assertThat(thumbnail.resource().contentLength()).isLessThan(Files.size(path));
        try (var stream = thumbnail.resource().getInputStream()) {
            BufferedImage preview = ImageIO.read(stream);
            assertThat(preview.getWidth()).isEqualTo(480);
            assertThat(preview.getRGB(0, 0) >>> 24).isZero();
            assertThat(preview.getRGB(80, 100) >>> 24).isEqualTo(255);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void keepsCameraOrientationInTheReducedJpeg(boolean jfifFirst) throws Exception {
        Path path = writeNoise("camera.jpg", 1200, 800, BufferedImage.TYPE_INT_RGB);
        byte[] original = Files.readAllBytes(path);
        int firstSegmentEnd = 4 + (Byte.toUnsignedInt(original[4]) << 8) + Byte.toUnsignedInt(original[5]);
        int offset = jfifFirst ? firstSegmentEnd : 2;
        // APP1 with an EXIF TIFF IFD setting orientation to 6 (90 degrees clockwise).
        byte[] orientation = HexFormat.of().parseHex("ffe1002245786966000049492a0008000000010012010300010000000600000000000000");
        try (var combined = new ByteArrayOutputStream()) {
            combined.write(original, 0, offset);
            combined.write(orientation);
            combined.write(original, offset, original.length - offset);
            Files.write(path, combined.toByteArray());
        }

        var thumbnail = previews.render(attachment(path, "image/jpeg"), THUMBNAIL);

        assertThat(thumbnail.resource().contentLength()).isLessThan(Files.size(path));
        assertDimensions(thumbnail, 480, 320);
        try (var stream = thumbnail.resource().getInputStream()) {
            assertThat(HexFormat.of().formatHex(stream.readAllBytes())).contains(HexFormat.of().formatHex(orientation));
        }
    }

    @Test
    void preservesPngFilesWithAnimationOrOrientationMetadata() throws Exception {
        Path path = writeNoise("photo.png", 1000, 500, BufferedImage.TYPE_INT_RGB);
        byte[] ordinaryPng = Files.readAllBytes(path);
        var original = attachment(path, "image/png");
        var files = java.util.Map.of(
            "acTL", HexFormat.of().parseHex("0000000200000000"),
            "eXIf", HexFormat.of().parseHex("49492a0008000000010012010300010000000600000000000000")
        );
        byte[] firstChunk = new byte[33]; // PNG signature and IHDR.
        System.arraycopy(ordinaryPng, 0, firstChunk, 0, firstChunk.length);
        for (var entry : files.entrySet()) {
            byte[] tag = entry.getKey().getBytes(StandardCharsets.US_ASCII), payload = entry.getValue();
            var crc = new CRC32();
            crc.update(tag);
            crc.update(payload);
            try (var output = new DataOutputStream(Files.newOutputStream(path))) {
                output.write(firstChunk);
                output.writeInt(payload.length);
                output.write(tag);
                output.write(payload);
                output.writeInt((int) crc.getValue());
                output.write(ordinaryPng, firstChunk.length, ordinaryPng.length - firstChunk.length);
            }
            assertThat(previews.render(original, THUMBNAIL)).isSameAs(original);
        }
    }

    @Test
    void fallsBackForSmallUnsupportedOrUnreadableInputs() throws Exception {
        var small = attachment(writeNoise("small.png", 12, 10, BufferedImage.TYPE_INT_RGB), "image/png");
        Path invalid = Files.writeString(directory.resolve("invalid.jpg"), "invalid");
        var unreadable = attachment(invalid, "image/jpeg");
        var webp = attachment(Files.writeString(directory.resolve("photo.webp"), "unhandled"), "image/webp");

        assertThat(previews.render(small, THUMBNAIL)).isSameAs(small);
        assertThat(previews.render(unreadable, THUMBNAIL)).isSameAs(unreadable);
        assertThat(previews.render(webp, DISPLAY)).isSameAs(webp);
    }

    @Test
    void rebuildsCachedPreviewWhenTheSourceFileChanges() throws Exception {
        Path path = writeNoise("sample.png", 1000, 500, BufferedImage.TYPE_INT_RGB);
        var original = attachment(path, "image/png");
        assertDimensions(previews.render(original, THUMBNAIL), 480, 240);
        assertDimensions(previews.render(original, THUMBNAIL), 480, 240);

        writeNoise("sample.png", 500, 1000, BufferedImage.TYPE_INT_RGB);
        Files.setLastModifiedTime(path, FileTime.from(Instant.parse("2026-12-01T01:00:00Z")));

        assertDimensions(previews.render(original, THUMBNAIL), 240, 480);
    }

    private Path writeNoise(String name, int width, int height, int type) throws Exception {
        var image = new BufferedImage(width, height, type);
        var random = new Random(141);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        Path path = directory.resolve(name);
        ImageIO.write(image, name.endsWith(".png") ? "PNG" : "JPEG", path.toFile());
        return path;
    }

    private static AttachmentDownloadResource attachment(Path path, String contentType) {
        return new AttachmentDownloadResource(path.getFileName().toString(), contentType, new FileSystemResource(path));
    }

    private static void assertDimensions(AttachmentDownloadResource resource, int width, int height) throws Exception {
        try (var input = resource.resource().getInputStream()) {
            BufferedImage image = ImageIO.read(input);
            assertThat(image.getWidth()).isEqualTo(width);
            assertThat(image.getHeight()).isEqualTo(height);
        }
    }
}
