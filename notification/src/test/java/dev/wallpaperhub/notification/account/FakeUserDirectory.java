package dev.wallpaperhub.notification.account;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.HashMap;
import java.util.Map;

/** The users of account in memory; {@link #down} makes account not answer. */
public class FakeUserDirectory implements UserDirectory {

    public final Map<String, UserInfo> users = new HashMap<>();
    public boolean down;

    public FakeUserDirectory with(String id, String locale) {
        users.put(id, new UserInfo(id, "User " + id.substring(id.length() - 2), id + "@example.org", locale));
        return this;
    }

    @Override
    public UserInfo find(String userId) {
        if (down) {
            throw AppException.dependencyDown("account");
        }
        UserInfo found = users.get(userId);
        if (found == null) {
            throw AppException.notFound("user.not-found");
        }
        return found;
    }
}
