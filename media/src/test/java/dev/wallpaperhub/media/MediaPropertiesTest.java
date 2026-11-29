package dev.wallpaperhub.media;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MediaPropertiesTest {

    private static final String KEY = "avatar/2026/07/ast_X/avatar_512.webp";

    @Test
    void theUrlOfAVariantIsTheBaseAndTheKey() {
        assertThat(new MediaProperties("http://localhost:9000/wallpaperhub-media").urlOf(KEY))
                .isEqualTo("http://localhost:9000/wallpaperhub-media/" + KEY);
    }

    @Test
    void aSlashAtTheEndOfTheBaseIsNotDoubled() {
        assertThat(new MediaProperties("http://localhost:9000/wallpaperhub-media/").urlOf(KEY))
                .isEqualTo("http://localhost:9000/wallpaperhub-media/" + KEY);
    }
}
