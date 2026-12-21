package dev.wallpaperhub.notification.events;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** How a locale of an event or a profile becomes one of the three languages. */
class RecipientsTest {

    @Test
    void theThreeLanguagesAreKept() {
        assertThat(Recipients.language("en")).isEqualTo("en");
        assertThat(Recipients.language("de")).isEqualTo("de");
        assertThat(Recipients.language("es")).isEqualTo("es");
    }

    @Test
    void aRegionIsCutOffAndTheCaseIgnored() {
        assertThat(Recipients.language("de-AT")).isEqualTo("de");
        assertThat(Recipients.language("ES")).isEqualTo("es");
    }

    @Test
    void anythingElseIsEnglish() {
        assertThat(Recipients.language("fr")).isEqualTo("en");
        assertThat(Recipients.language("")).isEqualTo("en");
        assertThat(Recipients.language(null)).isEqualTo("en");
    }
}
