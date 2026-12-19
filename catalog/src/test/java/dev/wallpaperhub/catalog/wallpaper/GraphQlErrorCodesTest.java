package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;

import graphql.ErrorType;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The codes of errors that no resolver made: invalid GraphQL is the caller's fault, anything else is ours. */
class GraphQlErrorCodesTest {

    private static GraphQLError error(ErrorType type) {
        return GraphqlErrorBuilder.newError().message("m").errorType(type).build();
    }

    @Test
    void anInvalidRequestIsBadUserInput() {
        for (ErrorType type : new ErrorType[] {ErrorType.InvalidSyntax, ErrorType.ValidationError}) {
            GraphQLError coded = GraphQlErrorCodes.withCode(error(type));

            assertThat(coded.getExtensions()).containsEntry("code", "BAD_USER_INPUT");
            assertThat(coded.getMessage()).isEqualTo("m");
        }
    }

    @Test
    void anErrorThatHasACodeIsLeftAlone() {
        GraphQLError own = GraphqlErrorBuilder.newError()
                .message("m")
                .extensions(Map.of("code", "NOT_FOUND"))
                .build();

        assertThat(GraphQlErrorCodes.withCode(own)).isSameAs(own);
    }

    @Test
    void anythingElseIsAnInternalError() {
        GraphQLError coded = GraphQlErrorCodes.withCode(error(ErrorType.DataFetchingException));

        assertThat(coded.getExtensions()).containsEntry("code", "INTERNAL_ERROR");
    }

    @Test
    void theClassificationsOfSpringGraphQlHaveTheirCodes() {
        assertThat(GraphQlErrorCodes.code("BAD_REQUEST")).isEqualTo("BAD_USER_INPUT");
        assertThat(GraphQlErrorCodes.code("UNAUTHORIZED")).isEqualTo("UNAUTHENTICATED");
        assertThat(GraphQlErrorCodes.code("FORBIDDEN")).isEqualTo("FORBIDDEN");
        assertThat(GraphQlErrorCodes.code("NOT_FOUND")).isEqualTo("NOT_FOUND");
        assertThat(GraphQlErrorCodes.code("INTERNAL_ERROR")).isEqualTo("INTERNAL_ERROR");
    }
}
