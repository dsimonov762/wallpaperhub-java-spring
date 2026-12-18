package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ExceptionClassifier;
import dev.wallpaperhub.platform.problem.Problems;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.web.Language;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.schema.DataFetchingEnvironment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.graphql.execution.DataFetcherExceptionResolverAdapter;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;

/**
 * What a failure of a resolver becomes: a GraphQL error whose {@code extensions.code} is one of the codes of the contract, with the
 * message in the language of {@code Accept-Language}, the same texts as the problem+json of the REST API. What is not known stays
 * an {@code INTERNAL_ERROR} that says nothing about the cause (Spring GraphQL logs it).
 */
final class GraphQlProblems extends DataFetcherExceptionResolverAdapter {

    /** The key of the GraphQL context under which the header is kept (see {@code GraphQlConfiguration}). */
    static final String LANGUAGE_KEY = "Accept-Language";

    private static final Logger LOG = LoggerFactory.getLogger(GraphQlProblems.class);

    private static final Map<String, String> CODES = Map.of(
            "validation-failed", "BAD_USER_INPUT",
            "unauthorized", "UNAUTHENTICATED",
            "forbidden", "FORBIDDEN",
            "not-found", "NOT_FOUND",
            "conflict", "CONFLICT",
            "payload-too-large", "PAYLOAD_TOO_LARGE",
            "unsupported-media", "UNSUPPORTED_MEDIA",
            "rate-limited", "RATE_LIMITED",
            "upstream-unavailable", "UPSTREAM_UNAVAILABLE");

    private final Messages messages;
    private final List<ExceptionClassifier> classifiers;

    GraphQlProblems(Problems problems, List<ExceptionClassifier> classifiers) {
        this.messages = problems.messages();
        this.classifiers = List.copyOf(classifiers);
    }

    /** What a failure says to the caller: the HTTP status it would have in REST, the localized message and the extensions. */
    record Failure(int status, String message, Map<String, Object> extensions) {}

    @Override
    protected GraphQLError resolveToSingleError(Throwable failure, DataFetchingEnvironment environment) {
        String lang = language(environment.getGraphQlContext().get(LANGUAGE_KEY));
        Failure known = translate(failure, lang);
        return known == null ? null : build(environment, known);
    }

    /** The failure as the contract wants it, or null when it is not one the caller should know about (a bug, then). */
    Failure translate(Throwable failure, String lang) {
        AppException problem = problem(failure);
        if (problem != null) {
            return describe(problem, lang);
        }
        if (failure instanceof ValidationFailedException invalid) {
            return invalid(invalid, lang);
        }
        return null;
    }

    private AppException problem(Throwable failure) {
        if (failure instanceof AppException app) {
            return app;
        }
        if (failure instanceof AccessDeniedException) {
            return AppException.forbidden(null);
        }
        if (failure instanceof AuthenticationException) {
            return new AppException(401, "unauthorized", null, Map.of());
        }
        for (ExceptionClassifier classifier : classifiers) {
            AppException known = classifier.classify(failure);
            if (known != null) {
                LOG.warn(
                        "a resolver failed with a known failure: {}",
                        failure.getClass().getSimpleName());
                return known;
            }
        }
        return null;
    }

    private Failure describe(AppException problem, String lang) {
        String code = CODES.get(problem.slug());
        if (code == null) {
            return null;
        }
        String detailKey = problem.code() != null && messages.has("error." + problem.code())
                ? "error." + problem.code()
                : "problem." + problem.slug() + ".detail";
        Map<String, Object> extensions = new LinkedHashMap<>();
        extensions.put("code", code);
        if (problem.code() != null) {
            extensions.put("reason", problem.code());
        }
        return new Failure(problem.status(), messages.text(lang, detailKey, problem.args()), extensions);
    }

    private Failure invalid(ValidationFailedException invalid, String lang) {
        List<Map<String, Object>> errors = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (ValidationFailedException.Issue issue : invalid.issues()) {
            Map<String, Object> args = new LinkedHashMap<>();
            String fieldKey = "field." + issue.field();
            args.put("field", messages.has(fieldKey) ? messages.text(lang, fieldKey, Map.of()) : issue.field());
            args.putAll(issue.args());
            String key = "validation." + issue.code();
            String text = messages.has(key)
                    ? messages.text(lang, key, args)
                    : messages.text(lang, "problem.validation-failed.detail", args);
            texts.add(text);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("field", issue.field());
            entry.put("code", issue.code());
            entry.put("message", text);
            errors.add(entry);
        }
        Map<String, Object> extensions = new LinkedHashMap<>();
        extensions.put("code", "BAD_USER_INPUT");
        extensions.put("errors", errors);
        String message = texts.isEmpty()
                ? messages.text(lang, "problem.validation-failed.detail", Map.of())
                : String.join(" ", texts);
        return new Failure(400, message, extensions);
    }

    private static GraphQLError build(DataFetchingEnvironment environment, Failure failure) {
        ErrorType type =
                switch (failure.status()) {
                    case 401 -> ErrorType.UNAUTHORIZED;
                    case 403 -> ErrorType.FORBIDDEN;
                    case 404 -> ErrorType.NOT_FOUND;
                    default -> failure.status() < 500 ? ErrorType.BAD_REQUEST : ErrorType.INTERNAL_ERROR;
                };
        return GraphqlErrorBuilder.newError(environment)
                .errorType(type)
                .message(failure.message())
                .extensions(failure.extensions())
                .build();
    }

    /** The language of the request: its first {@code Accept-Language} tag, the default when there is none. */
    static String language(Object header) {
        if (header instanceof List<?> values) {
            return values.isEmpty() ? Language.DEFAULT : Language.of(String.valueOf(values.get(0)));
        }
        return Language.of(header == null ? null : header.toString());
    }
}
