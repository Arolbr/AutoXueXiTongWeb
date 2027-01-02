package com.superstar.web.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicRateLimiterTest {

    @Test
    void localFallbackCountsWithinWindowAndResetsAfterWindow() throws Exception {
        PublicRateLimiter limiter = new PublicRateLimiter(null);
        assertTrue(limiter.allow("k1", 2, 200));
        assertTrue(limiter.allow("k1", 2, 200));
        assertFalse(limiter.allow("k1", 2, 200));
        assertTrue(limiter.allow("k2", 1, 200), "different key has independent bucket");
        Thread.sleep(260);
        assertTrue(limiter.allow("k1", 2, 200), "window should expire");
    }

    @Test
    void repeatedFailuresTriggerTemporaryBanAndClearResets() throws Exception {
        PublicRateLimiter limiter = new PublicRateLimiter(null);
        String fail = "fail:ip1";
        String ban = "ban:ip1";
        for (int i = 0; i < 3; i++) {
            assertFalse(limiter.isBanned(ban));
            limiter.recordFailure(fail, ban, 3, 5000, 5000);
        }
        assertTrue(limiter.isBanned(ban));
        limiter.clear(ban);
        assertFalse(limiter.isBanned(ban));
    }

    @Test
    void invalidParametersAreRejectedSafely() {
        PublicRateLimiter limiter = new PublicRateLimiter(null);
        assertTrue(limiter.allow("", 0, 0));
        assertFalse(limiter.isBanned(""));
        limiter.recordFailure("", "", 0, 0, 0);
        limiter.ban("", 100);
        limiter.clear("");
    }
}
