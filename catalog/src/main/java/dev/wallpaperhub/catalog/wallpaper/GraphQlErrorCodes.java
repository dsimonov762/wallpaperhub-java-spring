package dev.wallpaperhub.catalog.wallpaper;

import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.graphql.server.WebGraphQlInterceptor;
import org.springframework.graphql.server.WebGraphQlRequest;
import org.springframework.graphql.server.WebGraphQlResponse;
import reactor.core.publisher.Mono;

/**
 * Gives {@code extensions.code} to the errors that the resolvers did not make: a request that is not valid GraphQL, a value of the
 * wrong type, an unknown field are {@code BAD_USER_INPUT}; anything else is an {@code INTERNAL_ERROR}. The errors of
 * {@link GraphQlProblems} have their code and stay as they are.
 */
final class GraphQlErrorCodes implements WebGraphQlInterceptor {

    @Override
    public Mono<WebGraphQlResponse> intercept(WebGraphQlRequest request, Chain chain) {
        return chain.next(request).map(response -> {
            if (response.getErrors().isEmpty()) {
                return response;
            }
            List<GraphQLError> errors = new ArrayList<>();
            for (GraphQLError error : response.getExecutionResult().getErrors()) {
                errors.add(withCode(error));
            }
            return response.transform(builder -> builder.errors(errors).build());
        });
    }

    static GraphQLError withCode(GraphQLError error) {
        Map<String, Object> extensions = error.getExtensions();
        if (extensions != null && extensions.containsKey("code")) {
            return error;
        }
        Map<String, Object> all = new LinkedHashMap<>();
        if (extensions != null) {
            all.putAll(extensions);
        }
        all.put("code", code(String.valueOf(error.getErrorType())));
        GraphqlErrorBuilder<?> builder = GraphqlErrorBuilder.newError()
                .message(error.getMessage())
                .errorType(error.getErrorType())
                .extensions(all);
        if (error.getLocations() != null) {
            builder.locations(error.getLocations());
        }
        if (error.getPath() != null) {
            builder.path(error.getPath());
        }
        return builder.build();
    }

    /** The classification that graphql-java or Spring GraphQL gave, as the code of the contract. */
    static String code(String classification) {
        return switch (classification) {
            case "InvalidSyntax", "ValidationError", "OperationNotSupported", "BAD_REQUEST" -> "BAD_USER_INPUT";
            case "UNAUTHORIZED" -> "UNAUTHENTICATED";
            case "FORBIDDEN" -> "FORBIDDEN";
            case "NOT_FOUND" -> "NOT_FOUND";
            default -> "INTERNAL_ERROR";
        };
    }
}
