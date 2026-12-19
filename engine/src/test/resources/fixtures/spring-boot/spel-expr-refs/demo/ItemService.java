package demo;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

@Service
public class ItemService {
    @Value("${mail.from:noreply@example.com}")
    private String from;

    @PreAuthorize(
            "@guard.canEdit(#id) and @featureFlags.betaEnabled and @policy.allow(#user) and T(demo.AuthUtil).isAdmin()")
    @Cacheable(value = "items", condition = "#root.target.isCacheable(#id)", unless = "#this.shouldSkip(#result)")
    public String load(long id, String user) {
        return from + id + user;
    }

    public boolean isCacheable(long id) {
        return id > 0;
    }

    public boolean shouldSkip(String res) {
        return res == null;
    }

    @PreAuthorize("isAuthenticated()")
    public void deadSecuredMethod() {}
}
