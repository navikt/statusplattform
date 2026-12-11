package no.nav.statusplattform.infrastructure;

import com.nimbusds.jwt.JWTClaimsSet;
import org.junit.jupiter.api.Test;

import javax.security.sasl.AuthenticationException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthenticationFilterTest {
    private final AuthenticationFilter filter = new AuthenticationFilter();

    @Test
    void acceptsOnlyConfiguredApplicationRole() throws Exception {
        assertEquals("application_access", filter.createPortalPrincipalFromAdClaims(new JWTClaimsSet.Builder()
                .claim("roles", List.of("access_as_application")).build()).getName());

        for (List<String> roles : List.of(List.<String>of(), List.of("unrelated-role"))) {
            assertThrows(AuthenticationException.class, () -> filter.createPortalPrincipalFromAdClaims(
                    new JWTClaimsSet.Builder().claim("roles", roles).build()));
        }
        assertThrows(AuthenticationException.class,
                () -> filter.createPortalPrincipalFromAdClaims(new JWTClaimsSet.Builder().build()));
    }

    @Test
    void preservesDelegatedUserScope() throws Exception {
        assertEquals("Test User", filter.createPortalPrincipalFromAdClaims(new JWTClaimsSet.Builder()
                .claim("scp", "defaultaccess").claim("name", "Test User").build()).getName());
        assertThrows(AuthenticationException.class, () -> filter.createPortalPrincipalFromAdClaims(
                new JWTClaimsSet.Builder().claim("scp", "unrelated-scope").build()));
    }

    @Test
    void rejectsAnonymousWritesButAllowsPublicReads() throws Exception {
        for (String method : List.of("POST", "PUT", "DELETE")) {
            AtomicInteger status = new AtomicInteger(200);
            HttpServletResponse response = (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class}, (proxy, called, args) -> {
                        if (called.getName().equals("sendError")) {
                            status.set((Integer) args[0]);
                        }
                        return null;
                    });
            filter.doFilter(request(method), response,
                    (request, ignored) -> { throw new AssertionError("Anonymous write allowed"); });
            assertEquals(401, status.get());
        }
        AtomicBoolean called = new AtomicBoolean();
        filter.doFilter(request("GET"), null, (request, response) -> called.set(true));
        assertTrue(called.get());
    }

    @Test
    void rejectsAnonymousTeamCatalogReads() throws Exception {
        for (String path : List.of("/teams", "/teams/check-user")) {
            AtomicInteger status = new AtomicInteger(200);
            filter.doFilter(request("GET", "/rest" + path), errorRecorder(status),
                    (request, ignored) -> { throw new AssertionError("Anonymous team catalog read allowed"); });
            assertEquals(401, status.get());
        }
    }

    private HttpServletResponse errorRecorder(AtomicInteger status) {
        return (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{HttpServletResponse.class}, (proxy, called, args) -> {
                    if (called.getName().equals("sendError")) {
                        status.set((Integer) args[0]);
                    }
                    return null;
                });
    }

    private HttpServletRequest request(String method) {
        return request(method, "/rest/Dashboard");
    }

    private HttpServletRequest request(String method, String uri) {
        return (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, called, args) -> switch (called.getName()) {
                    case "getMethod" -> method;
                    case "getRequestURI" -> uri;
                    case "getContextPath" -> "/rest";
                    default -> null;
                });
    }
}
