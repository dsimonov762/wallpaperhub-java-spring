package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;

class ImageAnalysisTest {

    /** A picture whose colour at x, y is {@code colour.applyAsInt(x, y)} ({@code 0xRRGGBB}). */
    private static Raster raster(int width, int height, IntBinaryOperator colour) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, colour.applyAsInt(x, y));
            }
        }
        return new Raster(image);
    }

    @Test
    void aBlackPictureHasTheBlurhashOfTheSeedPlaceholder() {
        // the template's seed builder uses this string for "no picture": 4x3 components, no detail, black
        assertThat(ImageAnalysis.blurhash(raster(96, 54, (x, y) -> 0x000000), 4, 3))
                .isEqualTo("L00000fQfQfQfQfQfQfQfQfQfQfQ");
    }

    @Test
    void aBlurhashHasTheLengthOfItsComponents() {
        String hash = ImageAnalysis.blurhash(raster(96, 54, (x, y) -> ((x * 2) << 16) | (y * 4)), 4, 3);

        assertThat(hash).hasSize(1 + 1 + 4 + 2 * (4 * 3 - 1)).startsWith("L");
        assertThat(ImageAnalysis.blurhash(raster(32, 32, (x, y) -> 0x2b3a2f), 4, 3))
                .hasSize(28);
    }

    @Test
    void theColourOfAPictureIsInItsBlurhash() {
        String green = ImageAnalysis.blurhash(raster(96, 54, (x, y) -> 0x2b3a2f), 4, 3);
        String red = ImageAnalysis.blurhash(raster(96, 54, (x, y) -> 0xaa2222), 4, 3);

        assertThat(green).isNotEqualTo(red);
        // the DC term (the average colour) is the 4 characters after the two of the header
        assertThat(green.substring(0, 2)).isEqualTo("L0");
    }

    @Test
    void aPerceptualHashIsSixtyFourBits() {
        assertThat(ImageAnalysis.perceptualHash(raster(96, 54, (x, y) -> x * 2 * 0x010101)))
                .hasSize(64)
                .matches("[01]{64}");
    }

    @Test
    void aPictureThatGetsDarkerToTheRightIsAllOnesAndTheOtherWayAllZeros() {
        String darkerToTheRight = ImageAnalysis.perceptualHash(raster(90, 80, (x, y) -> (255 - x * 2) * 0x010101));
        String brighterToTheRight = ImageAnalysis.perceptualHash(raster(90, 80, (x, y) -> x * 2 * 0x010101));

        assertThat(darkerToTheRight).isEqualTo("1".repeat(64));
        assertThat(brighterToTheRight).isEqualTo("0".repeat(64));
    }

    @Test
    void theSamePictureInAnotherSizeHasTheSameHash() {
        Raster small = raster(90, 80, (x, y) -> x * 10 / 90 % 2 == 0 ? 0xf0f0f0 : 0x303030);
        Raster twice = raster(180, 160, (x, y) -> x * 10 / 180 % 2 == 0 ? 0xf0f0f0 : 0x303030);

        assertThat(ImageAnalysis.perceptualHash(twice)).isEqualTo(ImageAnalysis.perceptualHash(small));
    }

    @Test
    void aSolidPictureHasOneColour() {
        assertThat(ImageAnalysis.palette(raster(32, 32, (x, y) -> 0x2b3a2f), 5)).containsExactly("#2b3a2f");
    }

    @Test
    void fourColouredQuartersGiveFourColours() {
        Raster quarters = raster(20, 20, (x, y) -> {
            if (x < 10) {
                return y < 10 ? 0xff0000 : 0x00ff00;
            }
            return y < 10 ? 0x0000ff : 0xffff00;
        });

        assertThat(ImageAnalysis.palette(quarters, 5))
                .containsExactlyInAnyOrder("#ff0000", "#00ff00", "#0000ff", "#ffff00");
    }

    @Test
    void theMostFrequentColourComesFirst() {
        Raster mostlyBlue = raster(20, 20, (x, y) -> x < 15 ? 0x0000ff : 0xff0000);

        assertThat(ImageAnalysis.palette(mostlyBlue, 5)).containsExactly("#0000ff", "#ff0000");
    }

    @Test
    void aGradientGivesTheRequestedNumberOfColoursAtMost() {
        assertThat(ImageAnalysis.palette(raster(64, 36, (x, y) -> ((x * 4) << 16) | ((y * 7) << 8)), 5))
                .hasSizeBetween(2, 5)
                .allMatch(colour -> colour.matches("#[0-9a-f]{6}"));
    }
}
