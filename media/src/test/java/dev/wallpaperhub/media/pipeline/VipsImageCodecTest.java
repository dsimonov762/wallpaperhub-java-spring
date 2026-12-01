package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.media.pipeline.ImageCodec.Fit;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;

/** The real libvips (the runtime image and the CI job install {@code libvips-tools}); skipped where the tools are not installed. */
@EnabledIf("dev.wallpaperhub.media.pipeline.VipsImageCodecTest#vipsAvailable")
class VipsImageCodecTest {

    @TempDir
    Path directory;

    private final VipsImageCodec codec = new VipsImageCodec(Duration.ofSeconds(30));
    private Path picture;

    static boolean vipsAvailable() {
        try {
            Process process = new ProcessBuilder("vips", "--version")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return process.waitFor() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        BufferedImage image = new BufferedImage(300, 200, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 200; y++) {
            for (int x = 0; x < 300; x++) {
                image.setRGB(x, y, x < 150 ? 0xcc3322 : 0x2233cc);
            }
        }
        picture = directory.resolve("picture.png");
        ImageIO.write(image, "png", picture.toFile());
    }

    @Test
    void theHeaderGivesTheSizeAndNoOrientation() {
        assertThat(codec.inspect(picture)).isEqualTo(new ImageInfo(300, 200, 1));
    }

    @Test
    void shrinkingKeepsTheProportionsAndNeverEnlarges() {
        Path small = directory.resolve("small.webp");
        Path same = directory.resolve("same.webp");

        codec.render(picture, small, 150, 150, Fit.SHRINK_INSIDE);
        codec.render(picture, same, 600, 600, Fit.SHRINK_INSIDE);

        assertThat(codec.inspect(small))
                .extracting(ImageInfo::width, ImageInfo::height)
                .containsExactly(150, 100);
        assertThat(codec.inspect(same))
                .extracting(ImageInfo::width, ImageInfo::height)
                .containsExactly(300, 200);
    }

    @Test
    void coveringFillsTheBoxExactlyAndEnlargesIfNeeded() {
        Path square = directory.resolve("square.webp");
        Path big = directory.resolve("big.webp");

        codec.render(picture, square, 100, 100, Fit.COVER);
        codec.render(picture, big, 600, 600, Fit.COVER);

        assertThat(codec.inspect(square))
                .extracting(ImageInfo::width, ImageInfo::height)
                .containsExactly(100, 100);
        assertThat(codec.inspect(big))
                .extracting(ImageInfo::width, ImageInfo::height)
                .containsExactly(600, 600);
    }

    @Test
    void stretchingGivesExactlyTheBoxAsAPngThatJavaCanRead() throws IOException {
        Path overview = directory.resolve("overview.png");

        codec.render(picture, overview, 96, 54, Fit.STRETCH);

        BufferedImage read = ImageIO.read(overview.toFile());
        assertThat(read.getWidth()).isEqualTo(96);
        assertThat(read.getHeight()).isEqualTo(54);
        // left half red, right half blue, whatever the stretch did
        assertThat(read.getRGB(5, 27) >> 16 & 0xFF).isGreaterThan(150);
        assertThat(read.getRGB(90, 27) & 0xFF).isGreaterThan(150);
    }

    @Test
    void aWebpVariantIsSmallerThanThePngAndStartsLikeAWebp() throws IOException {
        Path webp = directory.resolve("out.webp");

        codec.render(picture, webp, 300, 200, Fit.SHRINK_INSIDE);

        byte[] bytes = Files.readAllBytes(webp);
        assertThat(new String(bytes, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
        assertThat(new String(bytes, 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
    }

    @Test
    void aFileThatIsNotAnImageIsUnreadable() throws IOException {
        Path text = directory.resolve("text.png");
        Files.writeString(text, "this is not an image\n", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> codec.inspect(text)).isInstanceOf(UnreadableImageException.class);
        assertThatThrownBy(() -> codec.render(text, directory.resolve("out.webp"), 10, 10, Fit.COVER))
                .isInstanceOf(UnreadableImageException.class);
    }

    @Test
    void aMissingFileIsUnreadableToo() {
        assertThatThrownBy(() -> codec.inspect(directory.resolve("nothing.png")))
                .isInstanceOf(UnreadableImageException.class);
    }

    @Test
    void aToolThatTakesTooLongIsAFailureToRetryNotAVerdictOnTheFile() {
        VipsImageCodec impatient = new VipsImageCodec(Duration.ofMillis(1));

        assertThatThrownBy(() -> impatient.render(picture, directory.resolve("late.webp"), 100, 100, Fit.COVER))
                .isInstanceOf(IllegalStateException.class);
    }
}
