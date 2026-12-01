package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.wallpaperhub.media.pipeline.ImageCodec.Fit;
import org.junit.jupiter.api.Test;

class VariantSpecTest {

    @Test
    void aWallpaperHasAFullAPreviewAndAThumbnailThatKeepItsProportions() {
        assertThat(VariantSpec.of("WALLPAPER", new ImageInfo(3840, 2160, 1)))
                .extracting(VariantSpec::kind, VariantSpec::width, VariantSpec::height, VariantSpec::fit)
                .containsExactly(
                        tuple("FULL", 3840, 2160, Fit.SHRINK_INSIDE),
                        tuple("PREVIEW", 1280, 720, Fit.SHRINK_INSIDE),
                        tuple("THUMBNAIL", 320, 180, Fit.SHRINK_INSIDE));
    }

    @Test
    void theHeightIsRoundedUpSoTheWidthIsWhatDecides() {
        assertThat(VariantSpec.of("WALLPAPER", new ImageInfo(1920, 1081, 1)))
                .filteredOn(spec -> spec.kind().equals("PREVIEW"))
                .extracting(VariantSpec::height)
                .containsExactly(721);
    }

    @Test
    void aTurnedPictureIsMeasuredUpright() {
        // EXIF orientation 6: stored as 1080x1920, shown as 1920x1080
        assertThat(VariantSpec.of("WALLPAPER", new ImageInfo(1080, 1920, 6)))
                .extracting(VariantSpec::kind, VariantSpec::width, VariantSpec::height)
                .contains(tuple("FULL", 1920, 1080), tuple("PREVIEW", 1280, 720));
    }

    @Test
    void anAvatarIsCutIntoThreeSquares() {
        assertThat(VariantSpec.of("AVATAR", new ImageInfo(900, 600, 1)))
                .extracting(VariantSpec::kind, VariantSpec::width, VariantSpec::height, VariantSpec::fit)
                .containsExactly(
                        tuple("AVATAR_512", 512, 512, Fit.COVER),
                        tuple("AVATAR_128", 128, 128, Fit.COVER),
                        tuple("AVATAR_48", 48, 48, Fit.COVER));
    }

    @Test
    void aBannerIsCutToThreeToOneInTwoSizes() {
        assertThat(VariantSpec.of("BANNER", new ImageInfo(2000, 900, 1)))
                .extracting(VariantSpec::kind, VariantSpec::width, VariantSpec::height, VariantSpec::fit)
                .containsExactly(tuple("BANNER_1500", 1500, 500, Fit.COVER), tuple("BANNER_750", 750, 250, Fit.COVER));
    }

    @Test
    void theUprightSizeAndThePixelCount() {
        assertThat(new ImageInfo(100, 50, 1).uprightWidth()).isEqualTo(100);
        assertThat(new ImageInfo(100, 50, 8).uprightWidth()).isEqualTo(50);
        assertThat(new ImageInfo(100, 50, 8).uprightHeight()).isEqualTo(100);
        assertThat(new ImageInfo(100_000, 100_000, 1).pixels()).isEqualTo(10_000_000_000L);
    }
}
