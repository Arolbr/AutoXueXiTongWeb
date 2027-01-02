package com.superstar.web.service;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientIpResolverTest {

    @Test
    void defaultEmptyTrustedProxiesIgnoresForwardedHeadersEvenFromLoopback() {
        ClientIpResolver resolver = new ClientIpResolver("");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("127.0.0.1");
        req.addHeader("X-Forwarded-For", "203.0.113.9");
        req.addHeader("X-Real-IP", "203.0.113.9");
        assertEquals("127.0.0.1", resolver.resolve(req));
    }

    @Test
    void trustedLoopbackProxyUsesFirstValidForwardedIp() {
        ClientIpResolver resolver = new ClientIpResolver("127.0.0.1,::1");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("127.0.0.1");
        req.addHeader("X-Forwarded-For", "203.0.113.7, 127.0.0.1");
        assertEquals("203.0.113.7", resolver.resolve(req));
    }

    @Test
    void spoofedLeftmostForwardedValueIsIgnored() {
        ClientIpResolver resolver = new ClientIpResolver("127.0.0.1,::1");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("127.0.0.1");
        req.addHeader("X-Forwarded-For", "1.2.3.4, 203.0.113.7");
        assertEquals("203.0.113.7", resolver.resolve(req));
    }

    @Test
    void untrustedDirectClientCannotSpoofForwardedHeader() {
        ClientIpResolver resolver = new ClientIpResolver("127.0.0.1,::1");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("198.51.100.9");
        req.addHeader("X-Forwarded-For", "1.2.3.4");
        req.addHeader("X-Real-IP", "1.2.3.4");
        assertEquals("198.51.100.9", resolver.resolve(req));
    }

    @Test
    void invalidForwardedValuesAreIgnoredAndIpv4MappedIsNormalized() {
        ClientIpResolver resolver = new ClientIpResolver("127.0.0.1,::1");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("::ffff:127.0.0.1");
        req.addHeader("X-Forwarded-For", "not-an-ip, 2001:db8::5");
        assertEquals("2001:db8::5", resolver.resolve(req));
    }

    @Test
    void blankRemoteAndNoHeadersFallsBackToUnknown() {
        ClientIpResolver resolver = new ClientIpResolver("127.0.0.1");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("");
        assertEquals("unknown", resolver.resolve(req));
    }
}
