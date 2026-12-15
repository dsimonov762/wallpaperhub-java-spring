package dev.wallpaperhub.account.user;

import dev.wallpaperhub.account.audit.AuditWriter;
import dev.wallpaperhub.account.outbox.OutboxWriter;
import dev.wallpaperhub.account.outbox.UserEvents;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.web.ETags;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Reading, listing, changing and deleting profiles. Every change writes its audit row and, where the contract says so, its outbox
 * event in the same transaction. A deleted user ({@code deleted_at} set) does not exist for any read path.
 */
@Service
class UserService {

    private final UserRepository users;
    private final OutboxWriter outbox;
    private final AuditWriter audit;
    private final Clock clock;
    private final UserCache cache;

    UserService(UserRepository users, OutboxWriter outbox, AuditWriter audit, Clock clock, UserCache cache) {
        this.users = users;
        this.outbox = outbox;
        this.audit = audit;
        this.clock = clock;
        this.cache = cache;
    }

    @Transactional(readOnly = true)
    UserEntity get(UUID id) {
        return find(id);
    }

    /**
     * The profile for the read endpoints, from the cache when it can. Not transactional on purpose: no database connection is held
     * while Redis is asked, and the loader is a single repository call.
     */
    UserView view(UUID id) {
        return cache.get(id, () -> UserView.of(find(id)));
    }

    @Transactional(readOnly = true)
    Page<UserEntity> list(String q, UserStatus status, int page, int size, Sort sort) {
        List<Specification<UserEntity>> filters = new ArrayList<>();
        filters.add((root, query, cb) -> cb.isNull(root.get("deletedAt")));
        if (status != null) {
            filters.add((root, query, cb) -> cb.equal(root.get("status"), status.name()));
        }
        if (q != null && !q.isBlank()) {
            String pattern = "%" + escapeLike(q.strip().toLowerCase(Locale.ROOT)) + "%";
            filters.add((root, query, cb) -> cb.or(
                    cb.like(cb.lower(root.get("username")), pattern, '\\'),
                    cb.like(cb.lower(root.get("displayName")), pattern, '\\'),
                    cb.like(cb.lower(root.get("email")), pattern, '\\')));
        }
        return users.findAll(Specification.allOf(filters), PageRequest.of(page, size, sort));
    }

    /** The live users among {@code ids}; unknown and deleted ids are left out. */
    @Transactional(readOnly = true)
    List<UserEntity> byIds(Collection<UUID> ids) {
        return users.findAllById(ids).stream().filter(user -> !user.isDeleted()).toList();
    }

    /**
     * Gives every live user with {@code updated_at >= since} to {@code sink}, oldest first, {@code chunkSize} rows per query (each
     * chunk is its own short transaction, so no connection is held while a slow consumer is served). Stops when {@code sink}
     * returns false. A user changed while the stream runs may be seen twice, never skipped.
     */
    void updatedSince(Instant since, int chunkSize, Predicate<UserEntity> sink) {
        List<UserEntity> chunk = users.findByDeletedAtIsNullAndUpdatedAtGreaterThanEqualOrderByUpdatedAtAscIdAsc(
                since, PageRequest.ofSize(chunkSize));
        while (!chunk.isEmpty()) {
            for (UserEntity user : chunk) {
                if (!sink.test(user)) {
                    return;
                }
            }
            if (chunk.size() < chunkSize) {
                return;
            }
            UserEntity last = chunk.get(chunk.size() - 1);
            chunk = users.findAfter(last.getUpdatedAt(), last.getId(), PageRequest.ofSize(chunkSize));
        }
    }

    @Transactional
    UserEntity updateProfile(UUID id, UpdateProfileRequest request, Long expectedVersion) {
        UserEntity user = find(id);
        if (expectedVersion != null && expectedVersion.longValue() != user.getVersion()) {
            throw ETags.versionConflict();
        }
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        boolean displayNameChanged = false;
        if (request.getDisplayName() != null && !request.getDisplayName().equals(user.getDisplayName())) {
            before.put("displayName", user.getDisplayName());
            after.put("displayName", request.getDisplayName());
            user.changeDisplayName(request.getDisplayName());
            displayNameChanged = true;
        }
        if (request.bioGiven() && !Objects.equals(request.getBio(), user.getBio())) {
            before.put("bio", user.getBio());
            after.put("bio", request.getBio());
            user.changeBio(request.getBio());
        }
        if (request.getLocale() != null && !request.getLocale().equals(user.getLocale())) {
            before.put("locale", user.getLocale());
            after.put("locale", request.getLocale());
            user.changeLocale(request.getLocale());
        }
        if (after.isEmpty()) {
            return user; // nothing changes: same version, no event, no audit row
        }
        Instant now = now();
        user.touch(now);
        flush(user);
        audit.record(id, "PROFILE_UPDATED", id.toString(), before, after);
        evictAfterCommit(id);
        if (displayNameChanged) {
            outbox.add(UserEvents.profileUpdated(
                    UUID.randomUUID(), id, user.getUsername(), user.getDisplayName(), user.getAvatarUrl(), now));
        }
        return user;
    }

    /**
     * Links a media asset that the caller has already verified with media-service ({@link ProfileImages}) as the avatar or the
     * banner. Same asset and same URL: nothing changes (same version, no event, no audit row). The avatar is part of the
     * {@code profile-updated} snapshot, so an avatar change writes that event in the same transaction; the banner is not in it.
     */
    @Transactional
    UserEntity applyImage(UUID id, ImageKind kind, String assetId, String url, Long expectedVersion) {
        UserEntity user = find(id);
        if (expectedVersion != null && expectedVersion.longValue() != user.getVersion()) {
            throw ETags.versionConflict();
        }
        boolean avatar = kind == ImageKind.AVATAR;
        String oldAsset = avatar ? user.getAvatarAssetId() : user.getBannerAssetId();
        String oldUrl = avatar ? user.getAvatarUrl() : user.getBannerUrl();
        if (assetId.equals(oldAsset) && Objects.equals(url, oldUrl)) {
            return user;
        }
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        before.put(kind.assetField(), oldAsset);
        after.put(kind.assetField(), assetId);
        if (avatar) {
            user.changeAvatar(assetId, url);
        } else {
            user.changeBanner(assetId, url);
        }
        Instant now = now();
        user.touch(now);
        flush(user);
        audit.record(id, kind.auditAction(), id.toString(), before, after);
        evictAfterCommit(id);
        if (avatar) {
            outbox.add(UserEvents.profileUpdated(
                    UUID.randomUUID(), id, user.getUsername(), user.getDisplayName(), user.getAvatarUrl(), now));
        }
        return user;
    }

    /**
     * media-service finished an image ({@code media.asset.processed.v1}): the URL is stored, but only when the user still has <em>this</em> asset
     * linked (the user may have picked another one meanwhile, or the event may arrive before the user linked it: then the link reads the URL from
     * media itself, see {@link ProfileImages}) and only when the URL is new. An unknown or deleted user is not an error: the event is old news.
     * The actor of the audit row is the system. The avatar is part of the {@code profile-updated} snapshot, so it writes that event as well.
     *
     * @return whether anything changed
     */
    @Transactional
    boolean imageProcessed(UUID id, ImageKind kind, String assetId, String url) {
        UserEntity user = users.findById(id).filter(found -> !found.isDeleted()).orElse(null);
        if (user == null) {
            return false;
        }
        boolean avatar = kind == ImageKind.AVATAR;
        String linked = avatar ? user.getAvatarAssetId() : user.getBannerAssetId();
        String oldUrl = avatar ? user.getAvatarUrl() : user.getBannerUrl();
        if (!assetId.equals(linked) || url.equals(oldUrl)) {
            return false;
        }
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        before.put(kind.urlField(), oldUrl);
        after.put(kind.urlField(), url);
        link(user, kind, assetId, url);
        Instant now = now();
        user.touch(now);
        flush(user);
        audit.record(null, kind.processedAction(), id.toString(), before, after);
        evictAfterCommit(id);
        if (avatar) {
            outbox.add(UserEvents.profileUpdated(
                    UUID.randomUUID(), id, user.getUsername(), user.getDisplayName(), user.getAvatarUrl(), now));
        }
        return true;
    }

    /**
     * media-service refused an image ({@code media.asset.rejected.v1}): the link to it is removed, but only when it is still the linked asset and
     * still has no URL (an image that is shown is not taken away by a late message). Nothing visible changes, so there is no
     * {@code profile-updated} event.
     *
     * @return whether anything changed
     */
    @Transactional
    boolean imageRejected(UUID id, ImageKind kind, String assetId) {
        UserEntity user = users.findById(id).filter(found -> !found.isDeleted()).orElse(null);
        if (user == null) {
            return false;
        }
        boolean avatar = kind == ImageKind.AVATAR;
        String linked = avatar ? user.getAvatarAssetId() : user.getBannerAssetId();
        String url = avatar ? user.getAvatarUrl() : user.getBannerUrl();
        if (!assetId.equals(linked) || url != null) {
            return false;
        }
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        before.put(kind.assetField(), assetId);
        after.put(kind.assetField(), null);
        link(user, kind, null, null);
        user.touch(now());
        flush(user);
        audit.record(null, kind.rejectedAction(), id.toString(), before, after);
        evictAfterCommit(id);
        return true;
    }

    private static void link(UserEntity user, ImageKind kind, String assetId, String url) {
        if (kind == ImageKind.AVATAR) {
            user.changeAvatar(assetId, url);
        } else {
            user.changeBanner(assetId, url);
        }
    }

    /** The caller may delete themselves; an administrator may delete anyone. Others are refused before anything is looked up. */
    @Transactional
    void delete(UUID id, UUID actor, boolean actorIsAdmin) {
        if (!actorIsAdmin && !id.equals(actor)) {
            throw AppException.forbidden(null);
        }
        UserEntity user = find(id);
        Instant now = now();
        user.markDeleted(now);
        user.touch(now);
        flush(user);
        audit.record(actor, "USER_DELETED", id.toString(), null, null);
        outbox.add(UserEvents.deleted(UUID.randomUUID(), id, now));
        evictAfterCommit(id);
    }

    /** After the commit, so that no reader can fill the cache with the old row after the entry was removed and before the change is visible. */
    private void evictAfterCommit(UUID id) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cache.evict(id);
                }
            });
        } else {
            cache.evict(id);
        }
    }

    private UserEntity find(UUID id) {
        return users.findById(id)
                .filter(user -> !user.isDeleted())
                .orElseThrow(() -> AppException.notFound("user.not-found"));
    }

    private void flush(UserEntity user) {
        try {
            users.saveAndFlush(user);
        } catch (ObjectOptimisticLockingFailureException e) {
            throw ETags.versionConflict();
        }
    }

    /**
     * The profile of a user that Keycloak has just created (README 4.1 step 1): the row, the audit entry and the
     * {@code UserRegistered} event in one transaction. The actor of the audit entry is the new user.
     */
    @Transactional
    UserEntity createProfile(UUID id, String username, String email, String displayName, String locale) {
        Instant now = now();
        UserEntity user = users.saveAndFlush(UserEntity.create(id, username, email, displayName, locale, now));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("username", username);
        after.put("displayName", displayName);
        after.put("locale", locale);
        audit.record(id, "USER_REGISTERED", id.toString(), null, after);
        outbox.add(UserEvents.registered(UUID.randomUUID(), id, username, email, locale, now));
        return user;
    }

    /** Milliseconds, like the events (Avro timestamp-millis) and like what a client sees after a round trip. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
