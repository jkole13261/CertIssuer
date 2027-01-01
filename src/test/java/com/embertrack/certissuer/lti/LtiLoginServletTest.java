package com.embertrack.certissuer.lti;

import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class LtiLoginServletTest {
    @Test
    void launchStateCanOnlyBeConsumedOnce() {
        Map<String, Object> attributes = new HashMap<>();
        HttpSession session = (HttpSession) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {HttpSession.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getAttribute" -> attributes.get(args[0]);
                    case "setAttribute" -> {
                        attributes.put((String) args[0], args[1]);
                        yield null;
                    }
                    case "removeAttribute" -> {
                        attributes.remove(args[0]);
                        yield null;
                    }
                    default -> null;
                });
        LtiLoginServlet.registerPending(session, "one-time-state",
                new PendingLogin("one-time-nonce", "https://certs.example.test/", Instant.now()));

        assertNotNull(LtiLoginServlet.consumePending(session, "one-time-state"));
        assertNull(LtiLoginServlet.consumePending(session, "one-time-state"));
    }
}
