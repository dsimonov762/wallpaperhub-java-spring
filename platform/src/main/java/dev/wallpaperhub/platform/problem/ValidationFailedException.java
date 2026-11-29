package dev.wallpaperhub.platform.problem;

import java.util.List;
import java.util.Map;

/**
 * A request that fails validation the service has to do by hand (a multipart upload has no bean to annotate): {@code 400
 * validation-failed} with one entry of {@code errors} per {@link Issue}. For a JSON body, put constraint annotations on the record
 * and let Spring raise the error.
 */
public class ValidationFailedException extends RuntimeException {

    /**
     * One field that is wrong.
     *
     * @param field the name of the field as in the contract; {@code field.<name>} in the bundles is its localized name
     * @param code a constraint code of the bundles: {@code validation.<code>} is the message ({@code NotNull}, {@code OneOf}, ...)
     * @param args values for the placeholders of that message, besides {@code {field}}
     */
    public record Issue(String field, String code, Map<String, Object> args) {

        public Issue(String field, String code) {
            this(field, code, Map.of());
        }
    }

    private final List<Issue> issues;

    public ValidationFailedException(List<Issue> issues) {
        super("validation failed: " + issues.stream().map(Issue::field).toList());
        this.issues = List.copyOf(issues);
    }

    public List<Issue> issues() {
        return issues;
    }
}
