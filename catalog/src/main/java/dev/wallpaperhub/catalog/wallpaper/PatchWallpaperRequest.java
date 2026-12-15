package dev.wallpaperhub.catalog.wallpaper;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * The body of {@code PATCH /wallpapers/{id}} (PatchWallpaperRequest of catalog.yaml): only the given fields change, and {@code
 * description} may be set to {@code null} to clear it. A record cannot tell "description is null" from "description is absent", so
 * this is a class whose {@code description} setter remembers that it was called (Jackson calls a setter for every property that is in
 * the JSON, also for null), as in account's {@code UpdateProfileRequest}.
 */
public class PatchWallpaperRequest {

    @Size(min = 1, max = 100)
    private String title;

    @Size(max = 2000)
    private String description;

    private List<@Pattern(regexp = "[a-z0-9-]{1,30}") String> tags;

    @Pattern(regexp = "NATURE|ABSTRACT|ANIMALS|ARCHITECTURE|SPACE|TECHNOLOGY|MINIMAL|OTHER")
    private String category;

    private boolean descriptionGiven;

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
        this.descriptionGiven = true;
    }

    public List<String> getTags() {
        return tags;
    }

    public void setTags(List<String> tags) {
        this.tags = tags;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    /** Whether the JSON had a {@code description} property, with a text or with null. (Not named like a getter: not a JSON property.) */
    boolean descriptionGiven() {
        return descriptionGiven;
    }

    /** The contract wants at least one field ({@code minProperties: 1}). */
    boolean isEmptyUpdate() {
        return title == null && !descriptionGiven && tags == null && category == null;
    }
}
