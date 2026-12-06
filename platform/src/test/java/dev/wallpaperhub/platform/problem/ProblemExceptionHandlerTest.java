package dev.wallpaperhub.platform.problem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.i18n.Messages;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.json.JsonMapper;

class ProblemExceptionHandlerTest {

    private final Problems problems =
            new Problems(Messages.load(JsonMapper.builder().build()));
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/users/me");

    /** A service that knows that its database errors are not bugs. */
    private static final ExceptionClassifier DATABASE =
            failure -> failure instanceof IllegalStateException ? AppException.dependencyDown("database") : null;

    @Test
    void anUnknownExceptionIsA500WithoutDetails() {
        var response = new ProblemExceptionHandler(problems).unexpected(new IllegalStateException("secret"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().toString()).doesNotContain("secret");
    }

    @Test
    void anExceptionThatAClassifierKnowsIsItsAnswer() {
        var response = new ProblemExceptionHandler(problems, List.of(DATABASE))
                .unexpected(new IllegalStateException("no connection"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        Map<String, Object> body = response.getBody();
        assertThat(body)
                .containsEntry("type", "https://wallpaperhub.dev/problems/upstream-unavailable")
                .containsEntry("status", 503)
                .containsEntry("code", "upstream.unavailable");
        assertThat(body.get("detail").toString()).contains("database").doesNotContain("no connection");
    }

    @Test
    void aClassifierThatDoesNotKnowTheExceptionLeavesItA500() {
        var response = new ProblemExceptionHandler(problems, List.of(DATABASE))
                .unexpected(new IllegalArgumentException("a bug"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(500);
    }

    @Test
    void aValidationFailedByHandListsEveryFieldInTheCallersLanguage() {
        request.addHeader("Accept-Language", "de");
        var response = new ProblemExceptionHandler(problems)
                .invalidByHand(
                        new ValidationFailedException(List.of(
                                new ValidationFailedException.Issue("file", "NotNull"),
                                new ValidationFailedException.Issue(
                                        "purpose", "OneOf", Map.of("allowed", "AVATAR, BANNER, WALLPAPER")))),
                        request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getHeaders().getFirst("Content-Language")).isEqualTo("de");
        Map<String, Object> body = response.getBody();
        assertThat(body).containsEntry("type", "https://wallpaperhub.dev/problems/validation-failed");
        assertThat((List<?>) body.get("errors")).hasSize(2);
        assertThat(body.get("errors").toString()).contains("file", "purpose", "AVATAR, BANNER, WALLPAPER");
    }

    private enum Color {
        RED,
        GREEN
    }

    @Test
    void aMissingParameterIsNamedInTheErrors() {
        var response = new ProblemExceptionHandler(problems)
                .missingParameter(new MissingServletRequestParameterException("q", "String"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        Map<String, Object> body = response.getBody();
        assertThat(body).containsEntry("type", "https://wallpaperhub.dev/problems/validation-failed");
        assertThat((List<?>) body.get("errors")).hasSize(1);
        assertThat(body.get("errors").toString()).contains("q", "NotNull");
    }

    @Test
    void aParameterThatIsNotOfItsTypeIsNamedInTheErrorsWithTheFormatRule() {
        var mismatch = mock(MethodArgumentTypeMismatchException.class);
        when(mismatch.getName()).thenReturn("page");
        doReturn(Integer.class).when(mismatch).getRequiredType();

        var response = new ProblemExceptionHandler(problems).badParameter(mismatch, request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat((List<?>) response.getBody().get("errors")).hasSize(1);
        assertThat(response.getBody().get("errors").toString()).contains("page", "Pattern");
    }

    @Test
    void anEnumParameterWithAnUnknownValueListsTheValues() {
        var mismatch = mock(MethodArgumentTypeMismatchException.class);
        when(mismatch.getName()).thenReturn("status");
        doReturn(Color.class).when(mismatch).getRequiredType();

        var response = new ProblemExceptionHandler(problems).badParameter(mismatch, request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().get("errors").toString()).contains("status", "OneOf", "RED, GREEN");
    }
}
