package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.search.SearchHits;
import dev.wallpaperhub.catalog.search.SearchQuery;
import dev.wallpaperhub.catalog.search.SearchUnavailableException;
import dev.wallpaperhub.catalog.search.WallpaperSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * {@code GET /wallpapers/search} (README 6.4): Elasticsearch finds the ids and the facets, MongoDB (the source of truth) gives the
 * wallpapers, so that what the caller sees is always the current document. When Elasticsearch cannot answer the search is a degraded
 * MongoDB query (text index; a title prefix for the autocomplete) and the facets that were asked for are empty.
 */
@Service
class WallpaperSearchService {

    private static final Logger LOG = LoggerFactory.getLogger(WallpaperSearchService.class);

    private final WallpaperStore store;
    private final WallpaperSearch search;

    WallpaperSearchService(WallpaperStore store, WallpaperSearch search) {
        this.store = store;
        this.search = search;
    }

    SearchPageResponse search(String callerId, SearchQuery query) {
        try {
            return fromIndex(callerId, query, search.search(query));
        } catch (SearchUnavailableException e) {
            LOG.warn("search for a page of results from MongoDB, not from Elasticsearch: {}", e.getMessage());
            return fromMongo(callerId, query);
        }
    }

    /**
     * The hits in the order of the index. An id that MongoDB does not have, or that is no longer {@code PUBLISHED}, is left out (the
     * index is a little behind): the page is then shorter than {@code size}, the total is the index's.
     */
    private SearchPageResponse fromIndex(String callerId, SearchQuery query, SearchHits hits) {
        Map<String, Document> found = store.findAll(hits.ids());
        List<Document> documents = new ArrayList<>();
        for (String id : hits.ids()) {
            Document document = found.get(id);
            if (document != null && "PUBLISHED".equals(document.getString("status"))) {
                documents.add(document);
            }
        }
        List<SearchPageResponse.FacetResponse> facets = new ArrayList<>();
        for (SearchHits.Facet facet : hits.facets()) {
            List<SearchPageResponse.BucketResponse> buckets = new ArrayList<>();
            for (SearchHits.Bucket bucket : facet.buckets()) {
                buckets.add(new SearchPageResponse.BucketResponse(bucket.value(), bucket.count()));
            }
            facets.add(new SearchPageResponse.FacetResponse(facet.key(), buckets));
        }
        return page(callerId, query, documents, hits.total(), facets);
    }

    private SearchPageResponse fromMongo(String callerId, SearchQuery query) {
        WallpaperFilter filter = new WallpaperFilter(query.category(), query.tags(), null, null, null);
        WallpaperStore.Slice slice = query.autocomplete()
                ? store.searchTitlePrefix(query.text(), filter, query.page(), query.size())
                : store.searchText(query.text(), filter, query.page(), query.size());
        List<SearchPageResponse.FacetResponse> facets = new ArrayList<>();
        for (String key : query.facets()) {
            facets.add(new SearchPageResponse.FacetResponse(key, List.of()));
        }
        return page(callerId, query, slice.items(), slice.total(), facets);
    }

    private SearchPageResponse page(
            String callerId,
            SearchQuery query,
            List<Document> documents,
            long total,
            List<SearchPageResponse.FacetResponse> facets) {
        List<String> ids = new ArrayList<>();
        for (Document document : documents) {
            ids.add(document.getString("_id"));
        }
        Set<String> favorites = store.favoritedBy(callerId, ids);
        List<WallpaperResponse> items = new ArrayList<>();
        for (Document document : documents) {
            items.add(WallpaperMapper.response(document, favorites.contains(document.getString("_id"))));
        }
        int totalPages = (int) ((total + query.size() - 1) / query.size());
        return new SearchPageResponse(items, query.page(), query.size(), total, totalPages, facets);
    }
}
