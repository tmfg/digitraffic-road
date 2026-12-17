package fi.livi.digitraffic.tie.data.controller;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import fi.livi.digitraffic.tie.AbstractRestWebTest;
import fi.livi.digitraffic.tie.controller.weathercam.WeathercamPermissionControllerV1;
import fi.livi.digitraffic.tie.service.aws.S3Service;
import fi.livi.digitraffic.tie.service.aws.S3Service.S3ImageObject;

/**
 * Uses the real CameraImageThumbnailService with a mocked S3 to check that no thumbnail is generated
 * for the history file (C1234567-versions.jpg) without versionId.
 */
public class WeathercamThumbnailOfVersionsFileTest extends AbstractRestWebTest {

    private static final String PRESET_ID = "C7777701";
    private static final String VERSIONS_FILE = PRESET_ID + "-versions.jpg";

    @MockitoBean
    private S3Service s3ServiceMock;

    @Autowired
    private ResourceLoader resourceLoader;

    @Test
    public void thumbnailOfVersionsFileIsNotGenerated() throws Exception {
        Mockito.when(s3ServiceMock.readImageAsync(anyString(), Mockito.eq(VERSIONS_FILE), isNull()))
            .thenReturn(CompletableFuture.completedFuture(
                new S3ImageObject(createJpeg(), Instant.now(), VERSIONS_FILE, "latestVersion")));

        final MockHttpServletResponse response = toMockResponse(
            executeGet(WeathercamPermissionControllerV1.WEATHERCAM_PATH + "/" + VERSIONS_FILE + "?thumbnail=true"));

        assertEquals(HttpStatus.OK.value(), response.getStatus());
        assertArrayEquals(readPlaceholder(), response.getContentAsByteArray(),
            "Expected image-not-available placeholder for versions file");
    }

    private static byte[] createJpeg() throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(100, 60, BufferedImage.TYPE_INT_RGB), "jpg", output);
        return output.toByteArray();
    }

    private byte[] readPlaceholder() throws IOException {
        try (final InputStream input = resourceLoader.getResource("classpath:img/image_not_available.jpg").getInputStream()) {
            return input.readAllBytes();
        }
    }
}
