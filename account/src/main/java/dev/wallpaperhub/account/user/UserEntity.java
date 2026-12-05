package dev.wallpaperhub.account.user;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

/**
 * A row of {@code users} (contracts/db-schema/postgres/account/V1__init.sql and V2__image_urls.sql; the schema is never created from this class,
 * Hibernate only validates it). The id is the Keycloak {@code sub} and is never generated here. {@code version} is the
 * optimistic lock and the ETag; {@code updatedAt} is maintained by the application, not by a trigger. The id is assigned, so
 * the entity says itself when it is new ({@link #create}): {@code save} then inserts, instead of looking the row up to decide.
 */
@Entity
@Table(name = "users")
public class UserEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    private String username;
    private String email;
    private String displayName;
    private String bio;
    private String locale;
    private String avatarAssetId;
    private String avatarUrl;
    private String bannerAssetId;
    private String bannerUrl;
    private String status;
    private Instant deletedAt;
    private Instant createdAt;
    private Instant updatedAt;

    @Version
    private long version;

    @Transient
    private boolean fresh;

    /** For JPA. */
    protected UserEntity() {}

    /** A new, active user (registration, WP-S1 increment 4). The e-mail address is stored in lower case. */
    public static UserEntity create(
            UUID id, String username, String email, String displayName, String locale, Instant now) {
        UserEntity user = new UserEntity();
        user.id = id;
        user.username = username;
        user.email = email.toLowerCase(java.util.Locale.ROOT);
        user.displayName = displayName;
        user.locale = locale;
        user.status = UserStatus.ACTIVE.name();
        user.createdAt = now;
        user.updatedAt = now;
        user.fresh = true;
        return user;
    }

    @Override
    public boolean isNew() {
        return fresh;
    }

    @PostPersist
    void persisted() {
        fresh = false;
    }

    @Override
    public UUID getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getEmail() {
        return email;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getBio() {
        return bio;
    }

    public String getLocale() {
        return locale;
    }

    public String getAvatarAssetId() {
        return avatarAssetId;
    }

    public String getAvatarUrl() {
        return avatarUrl;
    }

    public String getBannerAssetId() {
        return bannerAssetId;
    }

    public String getBannerUrl() {
        return bannerUrl;
    }

    public String getStatus() {
        return status;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version;
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public void changeDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public void changeBio(String bio) {
        this.bio = bio;
    }

    public void changeLocale(String locale) {
        this.locale = locale;
    }

    /** The URL is {@code null} while media-service still processes the asset (V2__image_urls.sql). */
    public void changeAvatar(String assetId, String url) {
        this.avatarAssetId = assetId;
        this.avatarUrl = url;
    }

    public void changeBanner(String assetId, String url) {
        this.bannerAssetId = assetId;
        this.bannerUrl = url;
    }

    public void markDeleted(Instant now) {
        this.deletedAt = now;
    }

    /** Sets {@code updated_at}; call it with every change. */
    public void touch(Instant now) {
        this.updatedAt = now;
    }
}
