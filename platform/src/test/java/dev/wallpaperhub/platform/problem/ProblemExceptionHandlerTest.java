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
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.DeserializationFeature;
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
    void aClientThatIsGoneIsNotAnError() {
        var response = new ProblemExceptionHandler(problems)
                .clientGone(new AsyncRequestNotUsableException("the client is gone"), request);

        assertThat(response).isNull();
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

    record Item(String name) {}

    record Body(String title, List<Item> items) {}

    /** What a service with {@code fail-on-unknown-properties} throws for this JSON, wrapped as Spring does. */
    private static HttpMessageNotReadableException refusedBy(String json) {
        var strict = JsonMapper.builder()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        try {
            strict.readValue(json, Body.class);
            throw new AssertionError("the mapper accepted " + json);
        } catch (tools.jackson.core.JacksonException e) {
            return new HttpMessageNotReadableException("JSON parse error", e, new MockHttpInputMessage(new byte[0]));
        }
    }

    @Test
    void anUnknownPropertyIsNamedInTheErrorsWithTheCodeUnknownProperty() {
        var response =
                new ProblemExceptionHandler(problems).malformed(refusedBy("{\"title\":\"t\",\"admin\":true}"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        Map<String, Object> body = response.getBody();
        assertThat(body).containsEntry("type", "https://wallpaperhub.dev/problems/validation-failed");
        assertThat((List<?>) body.get("errors")).hasSize(1);
        assertThat(body.get("errors").toString()).contains("field=admin", "code=UnknownProperty", "admin");
    }

    @Test
    void theMessageOfAnUnknownPropertyIsInTheCallersLanguage() {
        request.addHeader("Accept-Language", "de");
        var response = new ProblemExceptionHandler(problems).malformed(refusedBy("{\"admin\":true}"), request);

        assertThat(response.getHeaders().getFirst("Content-Language")).isEqualTo("de");
        assertThat(response.getBody().get("errors").toString()).contains("admin ist kein bekanntes Feld.");
    }

    @Test
    void aNestedUnknownPropertyIsNamedWithItsPath() {
        var response = new ProblemExceptionHandler(problems)
                .malformed(refusedBy("{\"items\":[{\"name\":\"a\"},{\"name\":\"b\",\"evil\":1}]}"), request);

        assertThat(response.getBody().get("errors").toString()).contains("field=items[1].evil");
    }

    @Test
    void theValueOfAnUnknownPropertyNeverComesBack() {
        var response =
                new ProblemExceptionHandler(problems).malformed(refusedBy("{\"admin\":\"secret-value-9\"}"), request);

        assertThat(response.getBody().toString()).doesNotContain("secret-value-9");
    }

    @Test
    void aVeryLongNameOfAnUnknownPropertyIsCutAt100Characters() {
        String longName = "x".repeat(150);
        var response = new ProblemExceptionHandler(problems).malformed(refusedBy("{\"" + longName + "\":1}"), request);

        assertThat(response.getBody().get("errors").toString()).contains("field=" + "x".repeat(100) + ",");
        assertThat(response.getBody().get("errors").toString()).doesNotContain("x".repeat(101));
    }

    @Test
    void aBodyThatIsNotJsonStaysAPlainValidationFailed() {
        var broken = new HttpMessageNotReadableException(
                "not JSON", new IllegalStateException("x"), new MockHttpInputMessage(new byte[0]));
        var response = new ProblemExceptionHandler(problems).malformed(broken, request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).doesNotContainKey("errors");
    }
}
