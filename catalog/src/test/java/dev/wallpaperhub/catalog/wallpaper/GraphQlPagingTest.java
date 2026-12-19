package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.catalog.wallpaper.GraphQlPaging.Chunk;
import dev.wallpaperhub.catalog.wallpaper.GraphQlPaging.Connection;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The rules of the contract for {@code first} and {@code after}, and the cursors that are made here. */
class GraphQlPagingTest {

    private static final String SCOPE = "wallpapers:all";

    /** The numbers 0 to 9, read page by page; every read is counted. */
    private static final class Numbers implements GraphQlPaging.Source<Integer> {

        final List<Integer> reads = new ArrayList<>();

        @Override
        public Chunk<Integer> page(int page, int size) {
            reads.add(page);
            List<Integer> items = new ArrayList<>();
            for (int n = page * size; n < Math.min(page * size + size, 10); n++) {
                items.add(n);
            }
            return new Chunk<>(items, 10);
        }
    }

    private static WallpaperResponse wallpaper(int n) {
        return WallpaperMapper.response(
                Fixtures.published(n, "2026-11-01T10:00:00Z", "NATURE", List.of(), Fixtures.BOB, 3840), false);
    }

    @Test
    void firstIsTwentyWhenLeftOutAndOneToOneHundredOtherwise() {
        assertThat(GraphQlPaging.first(null)).isEqualTo(20);
        assertThat(GraphQlPaging.first(1)).isEqualTo(1);
        assertThat(GraphQlPaging.first(100)).isEqualTo(100);
    }

    @Test
    void firstBelowOneOrAboveOneHundredIsRefused() {
        Throwable zero = catchThrowable(() -> GraphQlPaging.first(0));
        Throwable many = catchThrowable(() -> GraphQlPaging.first(101));

        assertThat(zero).isInstanceOf(ValidationFailedException.class);
        assertThat(Fixtures.status(many)).isEqualTo(400);
        assertThat(Fixtures.code(many)).isEqualTo("pagination.size-too-large");
    }

    @Test
    void aCursorStandsForItsPositionAndNoCursorForTheStart() {
        assertThat(GraphQlPaging.offset(null, SCOPE)).isZero();
        assertThat(GraphQlPaging.offset(GraphQlPaging.cursor(SCOPE, 7), SCOPE)).isEqualTo(7);
    }

    @Test
    void aCursorOfAnotherQueryIsRefused() {
        String cursor = GraphQlPaging.cursor("search:forest|CATEGORY", 7);

        Throwable failure = catchThrowable(() -> GraphQlPaging.offset(cursor, "search:forest|TAG"));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.invalid-cursor");
    }

    @Test
    void textThatIsNoCursorIsRefused() {
        String notOurs =
                Base64.getUrlEncoder().withoutPadding().encodeToString("o1:abc:5".getBytes(StandardCharsets.UTF_8));
        String noPosition = GraphQlPaging.cursor(SCOPE, 0);
        String tooFar = GraphQlPaging.cursor(SCOPE, 2_000_000);

        for (String text : List.of("", "!!!", "abc", notOurs, noPosition, tooFar, "x".repeat(600))) {
            Throwable failure = catchThrowable(() -> GraphQlPaging.offset(text, SCOPE));

            assertThat(Fixtures.code(failure)).as(text).isEqualTo("pagination.invalid-cursor");
        }
    }

    @Test
    void aWindowThatStartsOnAPageBoundaryReadsOnePage() {
        Numbers source = new Numbers();

        Chunk<Integer> chunk = GraphQlPaging.window(3, 3, source);

        assertThat(chunk.items()).containsExactly(3, 4, 5);
        assertThat(chunk.total()).isEqualTo(10);
        assertThat(source.reads).containsExactly(1);
    }

    @Test
    void aWindowThatStartsInTheMiddleOfAPageTakesTheEndOfOneAndTheStartOfTheNext() {
        Numbers source = new Numbers();

        Chunk<Integer> chunk = GraphQlPaging.window(2, 3, source);

        assertThat(chunk.items()).containsExactly(2, 3, 4);
        assertThat(source.reads).containsExactly(0, 1);
    }

    @Test
    void aWindowAtTheEndHasWhatThereIsAndReadsNoMore() {
        Numbers source = new Numbers();

        Chunk<Integer> chunk = GraphQlPaging.window(8, 5, source);

        assertThat(chunk.items()).containsExactly(8, 9);
        assertThat(source.reads).containsExactly(1);
    }

    @Test
    void everyEdgeHasACursorThatStartsBehindIt() {
        Chunk<WallpaperResponse> chunk = new Chunk<>(List.of(wallpaper(1), wallpaper(2)), 5);

        Connection connection = GraphQlPaging.connection(SCOPE, 4, 2, chunk);

        assertThat(connection.edges()).hasSize(2);
        assertThat(GraphQlPaging.offset(connection.edges().get(0).cursor(), SCOPE))
                .isEqualTo(5);
        assertThat(GraphQlPaging.offset(connection.edges().get(1).cursor(), SCOPE))
                .isEqualTo(6);
        assertThat(connection.totalCount()).isEqualTo(5);
        assertThat(connection.pageInfo().hasPreviousPage()).isFalse();
        assertThat(connection.pageInfo().hasNextPage()).isFalse();
        assertThat(connection.pageInfo().startCursor())
                .isEqualTo(connection.edges().get(0).cursor());
        assertThat(connection.pageInfo().endCursor())
                .isEqualTo(connection.edges().get(1).cursor());
    }

    @Test
    void aShortPageThatIsNotTheLastStillEndsAfterTheWholeWindow() {
        Chunk<WallpaperResponse> chunk = new Chunk<>(List.of(wallpaper(1)), 10);

        Connection connection = GraphQlPaging.connection(SCOPE, 0, 3, chunk);

        assertThat(connection.pageInfo().hasNextPage()).isTrue();
        assertThat(GraphQlPaging.offset(connection.pageInfo().endCursor(), SCOPE))
                .isEqualTo(3);
    }

    @Test
    void anEmptyPageHasNoCursors() {
        Connection connection = GraphQlPaging.connection(SCOPE, 0, 20, new Chunk<>(List.of(), 0));

        assertThat(connection.edges()).isEmpty();
        assertThat(connection.pageInfo().startCursor()).isNull();
        assertThat(connection.pageInfo().endCursor()).isNull();
        assertThat(connection.pageInfo().hasNextPage()).isFalse();
        assertThat(connection.totalCount()).isZero();
    }

    @Test
    void aFailureIsAnAppException() {
        Throwable failure = catchThrowable(() -> GraphQlPaging.offset("???", SCOPE));

        assertThat(failure).isInstanceOf(AppException.class);
    }
}
