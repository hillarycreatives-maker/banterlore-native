package com.banterlore.app;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class DeepLinkRouterTest {
    @Test
    public void routesCanonicalWebsiteLinks() {
        assertEquals("/post/abc?source=share#comments", DeepLinkRouter.routeFromIncomingUrl(
                "https://banterlore.app/post/abc?source=share#comments"));
        assertEquals("/user/123", DeepLinkRouter.routeFromIncomingUrl("https://www.banterlore.app/user/123"));
    }

    @Test
    public void routesCustomSchemeContentLinks() {
        assertEquals("/post/abc", DeepLinkRouter.routeFromIncomingUrl("banterlore://post/abc"));
        assertEquals("/song/abc", DeepLinkRouter.routeFromIncomingUrl("banterlore://song/abc"));
        assertEquals("/user/abc", DeepLinkRouter.routeFromIncomingUrl("banterlore://profile/abc"));
        assertEquals("/post/abc", DeepLinkRouter.routeFromIncomingUrl("banterlore://story/abc"));
    }

    @Test
    public void acceptsOnlySafeInAppRoutesAndTrustedHosts() {
        assertEquals("/notifications?tab=activity", DeepLinkRouter.routeFromIncomingUrl("/notifications?tab=activity"));
        assertNull(DeepLinkRouter.routeFromIncomingUrl("https://banterlore.app.evil.example/post/abc"));
        assertNull(DeepLinkRouter.routeFromIncomingUrl("https://banterlore.app@evil.example/post/abc"));
        assertNull(DeepLinkRouter.routeFromIncomingUrl("javascript:alert(1)"));
        assertNull(DeepLinkRouter.routeFromIncomingUrl("//evil.example/path"));
        assertNull(DeepLinkRouter.routeFromIncomingUrl("banterlore://auth-callback?code=secret"));
    }
}
