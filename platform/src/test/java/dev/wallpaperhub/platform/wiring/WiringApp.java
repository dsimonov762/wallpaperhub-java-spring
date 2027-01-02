package dev.wallpaperhub.platform.wiring;

import dev.wallpaperhub.platform.PlatformApplication;
import dev.wallpaperhub.platform.security.PublicPaths;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** A service as small as it gets: what {@code @PlatformApplication} gives it, and four routes to try it on. */
@PlatformApplication
@EnableMethodSecurity
class WiringApp {

    @Bean
    PublicPaths publicPaths() {
        return new PublicPaths("/open/**");
    }

    @RestController
    static class Routes {

        @GetMapping("/open/ping")
        Map<String, String> ping() {
            return Map.of("answer", "pong");
        }

        @GetMapping("/api/me")
        Map<String, Object> me(Authentication authentication) {
            List<String> roles = authentication.getAuthorities().stream()
                    .map(GrantedAuthority::getAuthority)
                    .sorted()
                    .toList();
            return Map.of("user", authentication.getName(), "roles", roles);
        }

        @GetMapping("/api/admin")
        @PreAuthorize("hasRole('admin')")
        Map<String, String> admin() {
            return Map.of("answer", "admin");
        }

        @GetMapping("/api/boom")
        Map<String, String> boom() {
            throw new IllegalStateException("kaboom with a secret detail");
        }
    }
}
