package dev.wallpaperhub.catalog.wallpaper;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.CoercingSerializeException;
import graphql.schema.GraphQLScalarType;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/** {@code scalar DateTime} of the contract: ISO-8601 in UTC, like the timestamps of the REST responses, for example {@code 2026-11-09T12:00:00Z}. */
final class DateTimeScalar {

    static final GraphQLScalarType TYPE = GraphQLScalarType.newScalar()
            .name("DateTime")
            .description("ISO-8601 date-time in UTC, for example 2026-11-09T12:00:00Z.")
            .coercing(new InstantCoercing())
            .build();

    private DateTimeScalar() {}

    static final class InstantCoercing implements Coercing<Instant, String> {

        @Override
        public String serialize(Object result, GraphQLContext context, Locale locale) {
            if (result instanceof Instant instant) {
                return DateTimeFormatter.ISO_INSTANT.format(instant);
            }
            throw new CoercingSerializeException("a DateTime is made of an Instant");
        }

        @Override
        public Instant parseValue(Object input, GraphQLContext context, Locale locale) {
            if (input instanceof String text) {
                return parse(text);
            }
            throw new CoercingParseValueException("a DateTime is a string");
        }

        @Override
        public Instant parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
            if (input instanceof StringValue text) {
                return parse(text.getValue());
            }
            throw new CoercingParseLiteralException("a DateTime is a string");
        }

        @Override
        public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
            return StringValue.of(serialize(input, context, locale));
        }

        private static Instant parse(String text) {
            try {
                return Instant.parse(text);
            } catch (DateTimeParseException e) {
                throw new CoercingParseValueException("not an ISO-8601 date-time in UTC");
            }
        }
    }
}
