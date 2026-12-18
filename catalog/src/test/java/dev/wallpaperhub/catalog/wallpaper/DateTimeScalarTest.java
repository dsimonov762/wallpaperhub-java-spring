package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.IntValue;
import graphql.language.StringValue;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.CoercingSerializeException;
import java.time.Instant;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** {@code DateTime}: ISO-8601 in UTC, as the REST responses have it. */
class DateTimeScalarTest {

    private static final GraphQLContext CONTEXT = GraphQLContext.getDefault();
    private final DateTimeScalar.InstantCoercing coercing = new DateTimeScalar.InstantCoercing();

    @Test
    void anInstantIsSerializedInUtc() {
        String text = coercing.serialize(Instant.parse("2026-11-09T12:00:00Z"), CONTEXT, Locale.ROOT);

        assertThat(text).isEqualTo("2026-11-09T12:00:00Z");
    }

    @Test
    void somethingThatIsNoInstantCannotBeSerialized() {
        Throwable failure = catchThrowable(() -> coercing.serialize("2026-11-09", CONTEXT, Locale.ROOT));

        assertThat(failure).isInstanceOf(CoercingSerializeException.class);
    }

    @Test
    void aStringIsParsedAsVariableAndAsLiteral() {
        Instant expected = Instant.parse("2026-11-09T12:00:00Z");

        Instant value = coercing.parseValue("2026-11-09T12:00:00Z", CONTEXT, Locale.ROOT);
        Instant literal = coercing.parseLiteral(
                StringValue.of("2026-11-09T12:00:00Z"), CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT);

        assertThat(value).isEqualTo(expected);
        assertThat(literal).isEqualTo(expected);
    }

    @Test
    void textThatIsNoDateTimeIsRefused() {
        Throwable value = catchThrowable(() -> coercing.parseValue("yesterday", CONTEXT, Locale.ROOT));
        Throwable number = catchThrowable(() -> coercing.parseValue(5, CONTEXT, Locale.ROOT));
        Throwable literal = catchThrowable(
                () -> coercing.parseLiteral(IntValue.of(1), CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT));

        assertThat(value).isInstanceOf(CoercingParseValueException.class);
        assertThat(number).isInstanceOf(CoercingParseValueException.class);
        assertThat(literal).isInstanceOf(CoercingParseLiteralException.class);
    }
}
