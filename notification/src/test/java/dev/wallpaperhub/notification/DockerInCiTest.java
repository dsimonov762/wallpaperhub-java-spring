package dev.wallpaperhub.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The tests of the stores skip themselves without Docker; on CI that would hide them, so there Docker is required. */
class DockerInCiTest {

    @Test
    void dockerIsAvailableOnCi() {
        if (System.getenv("CI") != null) {
            assertThat(RedisSupport.dockerAvailable())
                    .as("the integration tests need Docker on CI")
                    .isTrue();
        }
    }
}
