package dev.wallpaperhub.catalog.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/** The request bodies against the query templates of contracts/db-schema/elasticsearch/queries (the same JSON, the values filled in). */
class SearchQueriesTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** surefire runs in the module directory, contracts/ is in the repository root. */
    private static JsonNode template(String name) throws IOException {
        Path file = Path.of("..", "contracts", "db-schema", "elasticsearch", "queries", name);
        return MAPPER.readTree(Files.readString(file));
    }

    private static JsonNode body(SearchQuery query) {
        return MAPPER.readTree(MAPPER.writeValueAsString(SearchQueries.body(query)));
    }

    @Test
    void theFullTextQueryIsTheTemplateOfTheContractWithoutTheSizeFilters() throws IOException {
        List<String> tags = List.of("forest", "fog");
        SearchQuery query = new SearchQuery("misty pines", false, "NATURE", tags, List.of("CATEGORY", "TAG"), 0, 20);
        JsonNode expected = template("search.json");
        // the search endpoint has no minimum width or height: the last two filters of the template
        ArrayNode filter = (ArrayNode) expected.at("/query/function_score/query/bool/filter");
        filter.remove(5);
        filter.remove(4);

        assertThat(body(query)).isEqualTo(expected);
    }

    @Test
    void thePageIsAnOffsetAndNoFacetIsNoAggregation() {
        SearchQuery query = new SearchQuery("forest", false, null, List.of(), List.of(), 2, 10);

        JsonNode body = body(query);

        assertThat(body.get("from").asInt()).isEqualTo(20);
        assertThat(body.get("size").asInt()).isEqualTo(10);
        assertThat(body.has("aggs")).isFalse();
        JsonNode filter = body.at("/query/function_score/query/bool/filter");
        assertThat(filter.size()).isEqualTo(1);
        assertThat(filter.get(0).at("/term/status").asString()).isEqualTo("PUBLISHED");
    }

    @Test
    void onlyTheFacetsThatWereAskedForAreAggregated() {
        SearchQuery query = new SearchQuery("forest", false, null, List.of(), List.of("TAG"), 0, 20);

        JsonNode aggregations = body(query).get("aggs");

        assertThat(aggregations.propertyNames()).containsExactly("TAG");
        assertThat(aggregations.at("/TAG/terms/field").asString()).isEqualTo("tags");
        assertThat(aggregations.at("/TAG/terms/size").asInt()).isEqualTo(20);
    }

    @Test
    void theAutocompleteIsTheTemplateOfTheContractAndHasNoFacetsAndNoScoreSort() throws IOException {
        SearchQuery query = new SearchQuery("mis pin", true, null, List.of(), List.of(), 0, 10);

        JsonNode body = body(query);

        assertThat(body.get("query")).isEqualTo(template("autocomplete.json").get("query"));
        assertThat(body.get("size").asInt()).isEqualTo(10);
        assertThat(body.get("_source").asBoolean()).isFalse();
        assertThat(body.has("aggs")).isFalse();
        assertThat(body.has("sort")).isFalse();
    }

    @Test
    void theAutocompleteKeepsTheCategoryAndTheTags() {
        SearchQuery query = new SearchQuery("mis", true, "SPACE", List.of("stars"), List.of(), 0, 10);

        JsonNode filter = body(query).at("/query/bool/filter");

        assertThat(filter.size()).isEqualTo(3);
        assertThat(filter.get(1).at("/term/category").asString()).isEqualTo("SPACE");
        assertThat(filter.get(2).at("/term/tags").asString()).isEqualTo("stars");
    }
}
