package dev.wallpaperhub.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The mapper that Spring Boot builds from the real {@code application.yml} of the service: what a request body may contain. */
class JacksonSettingsTest {

    record Body(String name) {}

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
            .withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    void aPropertyThatTheContractDoesNotHaveIsRefused() {
        runner.run(context -> {
            JsonMapper mapper = context.getBean(JsonMapper.class);

            assertThat(mapper.readValue("{\"name\":\"a\"}", Body.class)).isEqualTo(new Body("a"));
            assertThatThrownBy(() -> mapper.readValue("{\"name\":\"a\",\"admin\":true}", Body.class))
                    .hasMessageContaining("admin");
        });
    }

    @Test
    void theAnswersOfOtherServicesAreStillReadWhateverTheyContain() {
        runner.run(context -> {
            JsonMapper mapper = context.getBean(JsonMapper.class);

            // Keycloak and media answer with more fields than the service uses: those are read as maps
            Map<String, Object> answer = mapper.readValue("{\"a\":1,\"unexpected\":2}", new TypeReference<>() {});
            assertThat(answer).containsKey("unexpected");
        });
    }
}
