package dev.wallpaperhub.platform.problem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.i18n.Messages;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.DirectFieldBindingResult;
import org.springframework.validation.beanvalidation.SpringValidatorAdapter;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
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

    // the other handlers

    private static final Validator VALIDATOR =
            Validation.buildDefaultValidatorFactory().getValidator();

    record Form(
            @NotBlank String username,
            @Size(min = 3, max = 20) String displayName,
            @Min(1) int page,
            @Max(100) int size) {}

    /** A form that breaks all four rules. */
    private static Form badForm() {
        return new Form("", "ab", 0, 500);
    }

    /** Only here to give {@link MethodArgumentNotValidException} a parameter. */
    static void submit(Form form) {}

    private static MethodParameter formParameter() throws NoSuchMethodException {
        return new MethodParameter(ProblemExceptionHandlerTest.class.getDeclaredMethod("submit", Form.class), 0);
    }

    @Test
    void anAppExceptionIsItsOwnStatusAndCode() {
        var response = new ProblemExceptionHandler(problems).app(AppException.notFound("asset.not-found"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody())
                .containsEntry("type", "https://wallpaperhub.dev/problems/not-found")
                .containsEntry("code", "asset.not-found")
                .containsEntry("instance", "/api/v1/users/me");
    }

    @Test
    void aBodyThatBreaksTheRulesNamesEveryFieldWithItsRuleAndItsLimits() throws NoSuchMethodException {
        Form form = badForm();
        var result = new DirectFieldBindingResult(form, "form");
        new SpringValidatorAdapter(VALIDATOR).validate(form, result);

        var response = new ProblemExceptionHandler(problems)
                .invalidBody(new MethodArgumentNotValidException(formParameter(), result), request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).containsEntry("type", "https://wallpaperhub.dev/problems/validation-failed");
        assertThat((List<?>) response.getBody().get("errors")).hasSize(4);
        assertThat(response.getBody().get("errors").toString())
                .contains("Username must not be blank.")
                .contains("Display name must be between 3 and 20 characters long.")
                .contains("Page must be at least 1.")
                .contains("Page size must be at most 100.")
                .contains("code=NotBlank", "code=Size", "code=Min", "code=Max");
    }

    @Test
    void aFieldErrorWithoutAConstraintStillGetsItsMessage() throws NoSuchMethodException {
        var result = new DirectFieldBindingResult(badForm(), "form");
        result.rejectValue("username", "NotBlank");

        var response = new ProblemExceptionHandler(problems)
                .invalidBody(new MethodArgumentNotValidException(formParameter(), result), request);

        assertThat(response.getBody().get("errors").toString()).contains("Username must not be blank.");
    }

    @Test
    void aFieldThatHasNoTextOfItsOwnIsNamedByItsPath() throws NoSuchMethodException {
        var result = new DirectFieldBindingResult(badForm(), "form");
        result.rejectValue("displayName", "NoSuchRule");

        var response = new ProblemExceptionHandler(problems)
                .invalidBody(new MethodArgumentNotValidException(formParameter(), result), request);

        assertThat(response.getBody().get("errors").toString()).contains("field=displayName", "code=NoSuchRule");
    }

    @Test
    void parametersThatBreakTheRulesAreListedInTheCallersLanguage() {
        request.addHeader("Accept-Language", "de");
        var violations = new ConstraintViolationException(VALIDATOR.validate(badForm()));

        var response = new ProblemExceptionHandler(problems).invalidParameters(violations, request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getHeaders().getFirst("Content-Language")).isEqualTo("de");
        assertThat((List<?>) response.getBody().get("errors")).hasSize(4);
        assertThat(response.getBody().get("errors").toString())
                .contains("code=Size", "code=Min", "muss mindestens 1 sein.");
    }

    @Test
    void aPathThatDoesNotExistIsA404() {
        var response = new ProblemExceptionHandler(problems).noSuchPath(mock(NoResourceFoundException.class), request);

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody()).containsEntry("type", "https://wallpaperhub.dev/problems/not-found");
    }

    @Test
    void aWrongMethodIsA405ThatSaysWhichMethodsAreAllowed() {
        var exception = new HttpRequestMethodNotSupportedException("POST", List.of("GET", "PUT"));

        var response = new ProblemExceptionHandler(problems).wrongMethod(exception, request);

        assertThat(response.getStatusCode().value()).isEqualTo(405);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getHeaders().getAllow()).containsExactlyInAnyOrder(HttpMethod.GET, HttpMethod.PUT);
        assertThat(response.getBody()).containsEntry("type", "https://wallpaperhub.dev/problems/forbidden");
    }

    @Test
    void aWrongMethodWithoutAListOfAllowedOnesHasNoAllowHeader() {
        var response = new ProblemExceptionHandler(problems)
                .wrongMethod(new HttpRequestMethodNotSupportedException("POST"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(405);
        assertThat(response.getHeaders().getAllow()).isEmpty();
    }

    @Test
    void aMediaTypeThatIsNotSupportedIsA415() {
        var response = new ProblemExceptionHandler(problems)
                .unsupportedMediaType(mock(HttpMediaTypeNotSupportedException.class), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(response.getBody()).containsEntry("type", "https://wallpaperhub.dev/problems/unsupported-media");
    }

    @Test
    void aBodyThatIsTooLargeIsA413() {
        var response =
                new ProblemExceptionHandler(problems).tooLarge(mock(MaxUploadSizeExceededException.class), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        assertThat(response.getBody()).containsEntry("type", "https://wallpaperhub.dev/problems/payload-too-large");
    }

    @Test
    void methodSecurityThatRefusesIsA401OrA403WithoutTheReason() {
        var handler = new ProblemExceptionHandler(problems);

        var unauthenticated = handler.unauthenticated(new BadCredentialsException("the token of ada"), request);
        var denied = handler.denied(new AccessDeniedException("ada may not"), request);

        assertThat(unauthenticated.getStatusCode().value()).isEqualTo(401);
        assertThat(unauthenticated.getBody()).containsEntry("type", "https://wallpaperhub.dev/problems/unauthorized");
        assertThat(unauthenticated.getBody().toString()).doesNotContain("the token of ada");
        assertThat(denied.getStatusCode().value()).isEqualTo(403);
        assertThat(denied.getBody().toString()).doesNotContain("ada may not");
    }
}
