package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.problem.ExceptionClassifier;
import dev.wallpaperhub.platform.problem.Problems;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.graphql.execution.RuntimeWiringConfigurer;
import org.springframework.graphql.server.WebGraphQlInterceptor;
import org.springframework.graphql.server.support.HttpRequestHeaderInterceptor;

/**
 * What Spring GraphQL needs besides the controller: the {@code DateTime} scalar of the schema, the language of the request in the
 * GraphQL context (for the messages of the errors) and the two error steps. The schema itself is the contract's, copied to
 * {@code graphql/catalog.graphqls} by the build (catalog/pom.xml), where Spring GraphQL looks for it.
 */
@Configuration(proxyBeanMethods = false)
class GraphQlConfiguration {

    @Bean
    RuntimeWiringConfigurer dateTimeScalar() {
        return builder -> builder.scalar(DateTimeScalar.TYPE);
    }

    @Bean
    HttpRequestHeaderInterceptor acceptLanguageInterceptor() {
        return HttpRequestHeaderInterceptor.builder()
                .mapHeader(GraphQlProblems.LANGUAGE_KEY)
                .build();
    }

    @Bean
    GraphQlProblems graphQlProblems(Problems problems, ObjectProvider<ExceptionClassifier> classifiers) {
        return new GraphQlProblems(problems, classifiers.orderedStream().toList());
    }

    @Bean
    WebGraphQlInterceptor graphQlErrorCodes() {
        return new GraphQlErrorCodes();
    }
}
