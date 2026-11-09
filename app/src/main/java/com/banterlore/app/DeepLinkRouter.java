package com.banterlore.app;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Locale;
import java.util.List;

/** Converts supported BanterLore links into local BrowserRouter paths. */
public final class DeepLinkRouter {
    private static final List<String> WEB_HOSTS = Arrays.asList("banterlore.app", "www.banterlore.app");
    private static final List<String> CONTENT_TYPES = Arrays.asList("post", "song", "user", "comic", "story", "profile");

    private DeepLinkRouter() {}

    /**
     * Returns a path/query/fragment suitable for the bundled SPA, or null when the URL
     * is not a trusted BanterLore content link. Relative in-app paths are also accepted
     * for notification payloads.
     */
    public static String routeFromIncomingUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        String candidate = rawUrl.trim();
        if (candidate.startsWith("/")) return safeLocalRoute(candidate);

        try {
            URI uri = new URI(candidate);
            String scheme = uri.getScheme();
            if (scheme == null) return null;
            scheme = scheme.toLowerCase(Locale.ROOT);

            String path;
            if ("https".equals(scheme) || "http".equals(scheme)) {
                String host = uri.getHost();
                if (host == null || !WEB_HOSTS.contains(host.toLowerCase(Locale.ROOT)) || uri.getUserInfo() != null) return null;
                path = uri.getRawPath();
                if (path == null || path.isEmpty()) path = "/";
            } else if ("banterlore".equals(scheme)) {
                String host = uri.getHost();
                if (host == null || !CONTENT_TYPES.contains(host.toLowerCase(Locale.ROOT))) return null;
                String type = host.toLowerCase(Locale.ROOT);
                if ("profile".equals(type)) type = "user";
                if ("story".equals(type)) type = "post";
                String contentPath = uri.getRawPath() == null ? "" : uri.getRawPath();
                path = "/" + type + contentPath;
            } else {
                return null;
            }

            if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
            if (uri.getRawFragment() != null) path += "#" + uri.getRawFragment();
            return safeLocalRoute(path);
        } catch (URISyntaxException | IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String safeLocalRoute(String route) {
        if (route == null || route.isEmpty() || route.charAt(0) != '/' || route.startsWith("//")) return null;
        if (route.indexOf('\\') >= 0 || route.indexOf('\n') >= 0 || route.indexOf('\r') >= 0) return null;
        return route;
    }
}
