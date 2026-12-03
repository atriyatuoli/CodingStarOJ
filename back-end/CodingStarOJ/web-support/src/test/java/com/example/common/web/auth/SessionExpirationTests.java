package com.example.common.web.auth;

import com.example.common.auth.SessionIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.MapSessionRepository;
import org.springframework.session.web.http.SessionRepositoryFilter;

import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

/** Fixed-time servlet protocol checks: Spring Session owns idle expiry, without sleeping. */
class SessionExpirationTests {
    @ParameterizedTest
    @CsvSource({"59999, true", "60000, false", "60001, false"})
    void identityExpiresAtTheIdleDeadline(long elapsedMillis, boolean authenticated) throws Exception {
        Instant start = Instant.parse("2026-10-21T00:00:00Z");
        var now = new AtomicReference<>(start);
        try (var time = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
            time.when(Instant::now).thenAnswer(invocation -> now.get());
            var repository = new MapSessionRepository(new ConcurrentHashMap<>());
            var filter = new SessionRepositoryFilter<>(repository);
            var login = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest(), login, (request, response) -> {
                var session = ((HttpServletRequest) request).getSession(true);
                session.setMaxInactiveInterval(60);
                SessionIdentity.write(session, 42L);
            });

            now.set(start.plusMillis(elapsedMillis));
            var next = new MockHttpServletRequest();
            next.setCookies(login.getCookie("SESSION"));
            filter.doFilter(next, new MockHttpServletResponse(), (request, response) -> {
                Long userId = SessionIdentity.readUserId(((HttpServletRequest) request).getSession(false));
                assertThat(userId).isEqualTo(authenticated ? 42L : null);
            });
        }
    }
}
