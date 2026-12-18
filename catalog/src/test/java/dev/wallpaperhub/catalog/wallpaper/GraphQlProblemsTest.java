package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.LIST;

import dev.wallpaperhub.catalog.wallpaper.GraphQlProblems.Failure;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ExceptionClassifier;
import dev.wallpaperhub.platform.problem.Problems;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import tools.jackson.databind.json.JsonMapper;

/** What a failure of a resolver says to the caller: the code of the contract and the message in the language of the request. */
class GraphQlProblemsTest {

    private static final Problems PROBLEMS =
            new Problems(Messages.load(JsonMapper.builder().build()));

    private final GraphQlProblems problems = new GraphQlProblems(PROBLEMS, List.of());

    @Test
    void anAppExceptionKeepsItsStatusAndGetsTheCodeOfTheContract() {
        Failure failure = problems.translate(AppException.notFound("wallpaper.not-found"), "en");

        assertThat(failure.status()).isEqualTo(404);
        assertThat(failure.message()).isEqualTo("Wallpaper not found.");
        assertThat(failure.extensions()).containsEntry("code", "NOT_FOUND");
        assertThat(failure.extensions()).containsEntry("reason", "wallpaper.not-found");
    }

    @Test
    void theMessageIsInTheLanguageOfTheRequest() {
        Failure failure = problems.translate(AppException.notFound("wallpaper.not-found"), "de");

        assertThat(failure.message()).isEqualTo("Hintergrundbild nicht gefunden.");
    }

    @Test
    void everyProblemTypeHasItsCode() {
        Map<Integer, String> expected = Map.of(
                401, "UNAUTHENTICATED",
                403, "FORBIDDEN",
                409, "CONFLICT",
                413, "PAYLOAD_TOO_LARGE",
                415, "UNSUPPORTED_MEDIA",
                429, "RATE_LIMITED",
                503, "UPSTREAM_UNAVAILABLE");
        Map<Integer, String> slugs = Map.of(
                401, "unauthorized",
                403, "forbidden",
                409, "conflict",
                413, "payload-too-large",
                415, "unsupported-media",
                429, "rate-limited",
                503, "upstream-unavailable");

        expected.forEach((status, code) -> {
            Failure failure = problems.translate(new AppException(status, slugs.get(status), null, Map.of()), "en");

            assertThat(failure.extensions()).as(slugs.get(status)).containsEntry("code", code);
            assertThat(failure.extensions()).doesNotContainKey("reason");
        });
    }

    @Test
    void aValidationFailureListsTheFieldsAndIsBadUserInput() {
        List<Issue> issues = List.of(new Issue("first", "Min", Map.of("min", 1)));

        Failure failure = problems.translate(new ValidationFailedException(issues), "en");

        assertThat(failure.status()).isEqualTo(400);
        assertThat(failure.extensions()).containsEntry("code", "BAD_USER_INPUT");
        assertThat(failure.extensions().get("errors")).asInstanceOf(LIST).hasSize(1);
        assertThat(failure.message()).isNotBlank();
    }

    @Test
    void securityExceptionsAreForbiddenAndUnauthenticated() {
        Failure denied = problems.translate(new AccessDeniedException("secret-detail"), "en");
        Failure anonymous = problems.translate(new BadCredentialsException("secret-detail"), "en");

        assertThat(denied.extensions()).containsEntry("code", "FORBIDDEN");
        assertThat(anonymous.extensions()).containsEntry("code", "UNAUTHENTICATED");
        assertThat(denied.message()).doesNotContain("secret-detail");
    }

    @Test
    void aFailureThatAClassifierKnowsIsItsAppException() {
        ExceptionClassifier mongoIsDown =
                failure -> failure instanceof IllegalStateException ? AppException.dependencyDown("mongo") : null;
        GraphQlProblems withClassifier = new GraphQlProblems(PROBLEMS, List.of(mongoIsDown));

        Failure failure = withClassifier.translate(new IllegalStateException("secret"), "en");

        assertThat(failure.extensions()).containsEntry("code", "UPSTREAM_UNAVAILABLE");
        assertThat(failure.message()).doesNotContain("secret");
    }

    @Test
    void aBugIsNotTranslatedSoThatNothingOfItLeaks() {
        assertThat(problems.translate(new IllegalStateException("password=hunter2"), "en"))
                .isNull();
        assertThat(problems.translate(AppException.notImplemented(), "en")).isNull();
    }

    @Test
    void theLanguageIsTheFirstTagOfTheHeader() {
        assertThat(GraphQlProblems.language(null)).isEqualTo("en");
        assertThat(GraphQlProblems.language("de-DE,de;q=0.9,en;q=0.8")).isEqualTo("de");
        assertThat(GraphQlProblems.language(List.of("es-ES", "en"))).isEqualTo("es");
        assertThat(GraphQlProblems.language(List.of())).isEqualTo("en");
        assertThat(GraphQlProblems.language("fr")).isEqualTo("en");
    }
}
