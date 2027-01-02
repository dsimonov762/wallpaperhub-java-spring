package dev.wallpaperhub.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StartupTest {

    @Test
    void absentAndBlankVariablesAreMissing() {
        Map<String, String> env = Map.of("A", "x", "B", "", "C", "   ");
        assertThat(Startup.missing(env::get, List.of("A", "B", "C", "D"))).containsExactly("B", "C", "D");
    }

    @Test
    void nothingIsMissingWhenEverythingIsSet() {
        assertThat(Startup.missing(name -> "v", Startup.COMMON_REQUIRED)).isEmpty();
    }

    @Test
    void theErrorLineIsJsonAndNamesTheVariable() {
        String line = Startup.errorLine(
                "account-service", "missing or empty required environment variable(s): OIDC_ISSUER_URI");
        assertThat(line)
                .startsWith("{")
                .endsWith("}")
                .contains("\"level\":\"error\"")
                .contains("OIDC_ISSUER_URI");
    }

    @Test
    void theErrorLineEscapesWhatWouldBreakTheJson() {
        String line = Startup.errorLine("a\"b\\c", "tab\there\nnew \"quoted\" back\\slash \u0001");

        assertThat(line)
                .contains("\"service\":\"a\\\"b\\\\c\"")
                .contains("tab\\u0009here\\u000anew \\\"quoted\\\" back\\\\slash \\u0001")
                .doesNotContain("\n")
                .doesNotContain("\t");
    }

    @Test
    void theErrorLineCarriesATimestampAndOneLineOnly() {
        String line = Startup.errorLine("svc", "m");

        assertThat(line).matches("\\{\"timestamp\":\"\\d{4}-\\d{2}-\\d{2}T[^\"]+Z\",.*\\}");
        assertThat(line.lines().count()).isEqualTo(1);
    }

    @Test
    void theCommonVariablesAreTheOnesOfTheServiceSpec() {
        assertThat(Startup.COMMON_REQUIRED)
                .containsExactly(
                        "OIDC_ISSUER_URI", "OIDC_JWKS_URI", "OIDC_CLIENT_ID", "OTEL_SERVICE_NAME", "APP_PROFILE");
    }

    @Test
    void aVariableOfTheServiceIsCheckedLikeTheCommonOnes() {
        Map<String, String> env = Map.of("DB_URL", "jdbc:postgresql://db/x", "DB_PASSWORD", " ");

        assertThat(Startup.missing(env::get, List.of("DB_URL", "DB_PASSWORD", "REDIS_URL")))
                .containsExactly("DB_PASSWORD", "REDIS_URL");
    }
}
