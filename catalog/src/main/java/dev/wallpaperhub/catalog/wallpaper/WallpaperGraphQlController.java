package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.search.SearchQuery;
import dev.wallpaperhub.catalog.wallpaper.GraphQlPaging.Chunk;
import dev.wallpaperhub.catalog.wallpaper.GraphQlPaging.Connection;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Controller;

/**
 * {@code POST /graphql}: the resolvers of contracts/graphql/catalog.graphqls. They ask the same services as the REST controllers,
 * so the visibility of a wallpaper, the favorites and the search are one implementation; this class turns arguments into calls and
 * pages into Relay connections. Every operation needs the token that the security filter has already checked.
 */
@Controller
class WallpaperGraphQlController {

    private static final String ROLE_PREFIX = "ROLE_";

    private final WallpaperService service;
    private final WallpaperSearchService search;
    private final GraphQlAuthors authors;
    private final ViewCounter views;

    WallpaperGraphQlController(
            WallpaperService service, WallpaperSearchService search, GraphQlAuthors authors, ViewCounter views) {
        this.service = service;
        this.search = search;
        this.authors = authors;
        this.views = views;
    }

    /** Null when the wallpaper is not there or the caller may not see it: for GraphQL both are the same answer. */
    @QueryMapping
    WallpaperResponse wallpaper(@Argument String id, Principal principal) {
        Authentication who = authentication(principal);
        String caller = WallpaperController.callerId(who);
        try {
            WallpaperResponse wallpaper = service.get(id, caller, WallpaperController.isModerator(who))
                    .wallpaper();
            WallpaperController.countView(views, wallpaper, caller);
            return wallpaper;
        } catch (AppException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        }
    }

    @QueryMapping
    Connection wallpapers(
            @Argument WallpaperFilter filter, @Argument Integer first, @Argument String after, Principal principal) {
        String caller = WallpaperController.callerId(authentication(principal));
        WallpaperFilter conditions = filter == null ? new WallpaperFilter(null, null, null, null, null) : filter;
        int size = GraphQlPaging.first(first);
        List<Issue> issues = WallpaperController.filterIssues(
                conditions.category(),
                conditions.tags(),
                conditions.authorId(),
                conditions.minWidth(),
                conditions.minHeight());
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        String scope = "wallpapers:" + conditions;
        long offset = GraphQlPaging.offset(after, scope);
        Chunk<WallpaperResponse> chunk = GraphQlPaging.window(offset, size, (page, count) -> {
            WallpaperPageResponse read = service.list(caller, conditions, WallpaperSort.NEWEST, page, count);
            return new Chunk<>(read.items(), read.totalItems());
        });
        return GraphQlPaging.connection(scope, offset, size, chunk);
    }

    @QueryMapping
    SearchResult search(
            @Argument String q,
            @Argument List<String> facets,
            @Argument Integer first,
            @Argument String after,
            Principal principal) {
        String caller = WallpaperController.callerId(authentication(principal));
        int size = GraphQlPaging.first(first);
        if (q.isBlank()) {
            Map<String, Object> limits = Map.of("min", 1, "max", SearchController.MAX_QUERY_LENGTH);
            throw new ValidationFailedException(List.of(new Issue("q", "Size", limits)));
        }
        if (q.length() > SearchController.MAX_QUERY_LENGTH) {
            throw AppException.validation("search.query-too-long", "max", SearchController.MAX_QUERY_LENGTH);
        }
        List<String> wanted = facets == null ? List.of() : List.copyOf(new LinkedHashSet<>(facets));
        String text = q.strip();
        String scope = "search:" + text + "|" + String.join(",", wanted);
        long offset = GraphQlPaging.offset(after, scope);
        AtomicReference<List<SearchPageResponse.FacetResponse>> answered = new AtomicReference<>(List.of());
        Chunk<WallpaperResponse> chunk = GraphQlPaging.window(offset, size, (page, count) -> {
            SearchQuery query = new SearchQuery(text, false, null, List.of(), wanted, page, count);
            SearchPageResponse read = this.search.search(caller, query);
            answered.set(read.facets());
            return new Chunk<>(read.items(), read.totalItems());
        });
        return new SearchResult(GraphQlPaging.connection(scope, offset, size, chunk), answered.get());
    }

    @QueryMapping
    Me me(Principal principal) {
        Authentication who = authentication(principal);
        List<String> roles = new ArrayList<>();
        for (GrantedAuthority authority : who.getAuthorities()) {
            String name = authority.getAuthority();
            if (name.startsWith(ROLE_PREFIX) && !roles.contains(name.substring(ROLE_PREFIX.length()))) {
                roles.add(name.substring(ROLE_PREFIX.length()));
            }
        }
        return new Me(WallpaperController.callerId(who), roles);
    }

    /** Most recently favorited first; the cursor is the keyset of the REST endpoint, and {@code totalCount} counts the rows. */
    @SchemaMapping(typeName = "Me", field = "favorites")
    Connection favorites(Me me, @Argument Integer first, @Argument String after) {
        int size = GraphQlPaging.first(first);
        WallpaperService.FavoritesWindow window = service.favoritesWindow(me.id(), size, after);
        return GraphQlPaging.favorites(window, service.countFavorites(me.id()));
    }

    /** What the caller authored, in every status, newest first. */
    @SchemaMapping(typeName = "Me", field = "wallpapers")
    Connection ownWallpapers(Me me, @Argument Integer first, @Argument String after) {
        int size = GraphQlPaging.first(first);
        String scope = "me.wallpapers:" + me.id();
        long offset = GraphQlPaging.offset(after, scope);
        Chunk<WallpaperResponse> chunk = GraphQlPaging.window(offset, size, (page, count) -> {
            WallpaperPageResponse read = service.myWallpapers(me.id(), page, count);
            return new Chunk<>(read.items(), read.totalItems());
        });
        return GraphQlPaging.connection(scope, offset, size, chunk);
    }

    @MutationMapping
    WallpaperResponse favoriteWallpaper(@Argument String id, Principal principal) {
        Authentication who = authentication(principal);
        String caller = WallpaperController.callerId(who);
        boolean moderator = WallpaperController.isModerator(who);
        service.favorite(id, caller, moderator);
        return service.get(id, caller, moderator).wallpaper();
    }

    @MutationMapping
    WallpaperResponse unfavoriteWallpaper(@Argument String id, Principal principal) {
        Authentication who = authentication(principal);
        String caller = WallpaperController.callerId(who);
        boolean moderator = WallpaperController.isModerator(who);
        service.unfavorite(id, caller, moderator);
        return service.get(id, caller, moderator).wallpaper();
    }

    /** The DataLoader of the contract: one call to account for all the wallpapers of the request. */
    @BatchMapping(typeName = "Wallpaper", field = "author")
    Map<WallpaperResponse, AuthorResponse> author(List<WallpaperResponse> wallpapers) {
        return authors.load(wallpapers);
    }

    private static Authentication authentication(Principal principal) {
        if (principal instanceof Authentication authentication) {
            return authentication;
        }
        throw new AppException(401, "unauthorized", null, Map.of());
    }
}
