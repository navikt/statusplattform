package no.nav.statusplattform.api;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import nav.statusplattform.core.entities.OpsMessageEntity;
import nav.statusplattform.core.entities.OtpVerificationEntity;
import nav.statusplattform.core.entities.SubscriptionEntity;
import nav.statusplattform.core.repositories.*;
import no.nav.statusplattform.api.Helpers.EmailService;
import no.nav.statusplattform.api.Helpers.NotificationQueueHelper;
import no.nav.statusplattform.infrastructure.AuthenticationFilter;
import no.nav.statusplattform.infrastructure.Oauth2TokenValidator;
import org.eclipse.jetty.http.HttpTester;
import org.eclipse.jetty.server.LocalConnector;
import org.eclipse.jetty.server.Server;
import org.fluentjdbc.DbContext;
import org.fluentjdbc.DbContextConnection;
import org.jsonbuddy.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class ApiHttpTest {
    private static RSAKey key;
    private final DbContext fixtures = new DbContext();
    private final Map<String, String> sentCodes = new ConcurrentHashMap<>();
    private DbContextConnection connection;
    private Server server;
    private LocalConnector connector;
    private StatusplattformApi api;
    private String validToken;

    @BeforeAll
    static void generateKey() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("test").generate();
    }

    @BeforeEach
    void start() throws Exception {
        var dataSource = TestDataSource.create();
        connection = fixtures.startConnection(dataSource);
        clean();
        var validator = new Oauth2TokenValidator("https://issuer.example.org", "status-api",
                (selector, context) -> List.of(key.toPublicJWK()));
        EmailService emailService = new EmailService(null, "test@example.org", "https://example.org") {
            @Override
            public void sendOtpEmail(String email, String code) {
                sentCodes.put(email, code);
            }
        };
        api = new StatusplattformApi("/rest", emailService,
                new AuthenticationFilter(validator, "test-api-key"));
        api.setDataSource(dataSource);
        api.setFrontEndLocation("https://example.org");
        server = new Server();
        connector = new LocalConnector(server);
        server.addConnector(connector);
        server.setHandler(api.get());
        server.start();
        validToken = token("status-api", "access_as_application");
    }

    @AfterEach
    void stop() throws Exception {
        try {
            if (server != null) {
                server.stop();
            }
        } finally {
            clean();
            connection.close();
        }
    }

    private void clean() {
        for (String table : List.of("notification_queue", "subscription_service", "subscription",
                "otp_verification", "otp_rate_limit")) {
            fixtures.table(table).whereExpression("1=1").executeDelete();
        }
        TestUtil.clearAllTableData(fixtures);
    }

    private String token(String audience, String role) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer("https://issuer.example.org")
                .audience(audience).subject("test-client").claim("roles", List.of(role))
                .issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT).keyID("test").build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private HttpTester.Response request(String method, String path, String body, String authorization) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = authorization == null ? "" : "Authorization: " + authorization + "\r\n";
        return HttpTester.parseResponse(connector.getResponse(method + " /rest" + path + " HTTP/1.1\r\n"
                + "Host: localhost\r\nConnection: close\r\nContent-Type: application/json\r\n"
                + headers + "Content-Length: " + bytes.length + "\r\n\r\n" + body));
    }

    private HttpTester.Response get(String path, boolean authenticated) throws Exception {
        return request("GET", path, "", authenticated ? "Bearer " + validToken : null);
    }

    private void assertError(int status, HttpTester.Response response) {
        assertEquals(status, response.getStatus(), response.getContent());
        assertTrue(response.get("Content-Type").startsWith("application/json"));
        JsonObject error = JsonObject.parse(response.getContent());
        assertEquals(status, error.requiredLong("status"));
        assertFalse(error.requiredString("message").isBlank());
        assertEquals(response.get("X-Request-ID"), error.requiredString("requestId"));
        assertFalse(response.getContent().contains("Exception"));
        assertFalse(response.getContent().contains("SELECT"));
    }

    @Test
    void returns401ForMissingInvalidOrWrongAudienceTokenAnd403ForWrongRole() throws Exception {
        for (String authorization : new String[]{null, "Bearer invalid", "Bearer " + token("another-api", "access_as_application")}) {
            HttpTester.Response response = request("POST", "/OpsMessage", "{}", authorization);
            assertError(401, response);
            assertEquals("Bearer", response.get("WWW-Authenticate"));
        }
        assertError(403, request("POST", "/OpsMessage", "{}",
                "Bearer " + token("status-api", "unrelated-role")));
        assertEquals(200, get("/OpsMessage", true).getStatus());
        assertEquals(200, request("GET", "/OpsMessage", "",
                new JsonObject().put("access_token", validToken).toJson()).getStatus());
    }

    @Test
    void returns400ForInvalidJsonMissingFieldsAndInvalidUuidsAnd404ForMissingResources() throws Exception {
        for (String body : List.of("{", "{}", "{\"email\":\"not-an-email\"}",
                "{\"email\":\"test@example.org\",\"serviceIds\":[],\"verificationToken\":\"not-a-uuid\"}",
                "{\"email\":\"test@example.org\",\"serviceIds\":[\"not-a-uuid\"],\"verificationToken\":\"" + UUID.randomUUID() + "\"}")) {
            assertError(400, request("POST", "/Subscription", body, null));
        }
        assertError(400, get("/Subscription/not-a-uuid", false));
        assertError(400, get("/OpsMessage/services?service_ids=not-a-uuid", false));
        for (String path : List.of("/Subscription/", "/OpsMessage/", "/Service/", "/Dashboard/")) {
            assertError(404, get(path + UUID.randomUUID(), false));
        }
        assertError(404, get("/does-not-exist", false));
    }

    @Test
    void returns409ForDuplicatesAndRollsBackOnDatabaseConflict() throws Exception {
        new AreaRepository(fixtures).save(new nav.statusplattform.core.entities.AreaEntity()
                .setName("existing").setContains_components(false));
        assertError(409, request("POST", "/Areas",
                "{\"name\":\"existing\",\"services\":[],\"containsComponents\":false}", "Bearer " + validToken));

        UUID proof = new OtpRepository(fixtures).save(new OtpVerificationEntity()
                .setEmail("test@example.org").setOtpCode("123456").setVerified(true)
                .setExpiresAt(ZonedDateTime.now().plusMinutes(10)));
        String body = "{\"email\":\"test@example.org\",\"serviceIds\":[\"" + UUID.randomUUID()
                + "\"],\"verificationToken\":\"" + proof + "\"}";
        assertError(409, request("POST", "/Subscription", body, null));
        assertTrue(new SubscriptionRepository(fixtures).findByEmail("test@example.org").isEmpty());
        assertTrue(new OtpRepository(fixtures).consumeVerificationToken("test@example.org", proof));
    }

    @Test
    void unexpectedFailuresReturnSafe500WithoutDatabaseDetails() throws Exception {
        api.setDataSource((javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{javax.sql.DataSource.class},
                (proxy, method, args) -> {
                    throw new java.sql.SQLException("SECRET database connection details", "08006");
                }));
        HttpTester.Response response = get("/OpsMessage", false);
        assertError(500, response);
        assertFalse(response.getContent().contains("SECRET"));
    }

    @Test
    void countsFailedOtpRequestsAndConsumesProofOnceAcrossHttpRequests() throws Exception {
        String email = "test@example.org";
        assertEquals(200, request("POST", "/Subscription/SendOtp", "{\"email\":\"" + email + "\"}", null).getStatus());
        String realCode = sentCodes.get(email);
        String wrongCode = realCode.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 3; i++) {
            assertError(400, request("POST", "/Subscription/VerifyOtp",
                    "{\"email\":\"" + email + "\",\"code\":\"" + wrongCode + "\"}", null));
        }
        assertError(400, request("POST", "/Subscription/VerifyOtp",
                "{\"email\":\"" + email + "\",\"code\":\"" + realCode + "\"}", null));
        assertEquals(3, fixtures.table("otp_verification").where("email", email)
                .singleObject(row -> row.getInt("attempts")).orElseThrow());

        String otherEmail = "other@example.org";
        request("POST", "/Subscription/SendOtp", "{\"email\":\"" + otherEmail + "\"}", null);
        var verified = request("POST", "/Subscription/VerifyOtp",
                "{\"email\":\"" + otherEmail + "\",\"code\":\"" + sentCodes.get(otherEmail) + "\"}", null);
        assertEquals(200, verified.getStatus(), verified.getContent());
        String proof = JsonObject.parse(verified.getContent()).requiredString("verificationToken");
        String create = "{\"email\":\"" + otherEmail + "\",\"serviceIds\":[],\"verificationToken\":\"" + proof + "\"}";
        assertEquals(200, request("POST", "/Subscription", create, null).getStatus());
        assertError(400, request("POST", "/Subscription", create, null));
    }

    @Test
    void concurrentOtpSendsRespectLimitAndReturn429WithRetryAfter() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = java.util.stream.IntStream.range(0, 8).mapToObj(i -> executor.submit(() ->
                    request("POST", "/Subscription/SendOtp", "{\"email\":\"test@example.org\"}", null))).toList();
            int allowed = 0;
            for (var pending : requests) {
                HttpTester.Response response = pending.get();
                if (response.getStatus() == 200) {
                    allowed++;
                } else {
                    assertError(429, response);
                    assertEquals("900", response.get("Retry-After"));
                }
            }
            assertEquals(5, allowed);
        }
        fixtures.table("otp_rate_limit").where("email", "test@example.org").update()
                .setField("window_start", ZonedDateTime.now().minusMinutes(16)).execute();
        assertEquals(200, request("POST", "/Subscription/SendOtp", "{\"email\":\"test@example.org\"}", null).getStatus());
    }

    @Test
    void publicMessagesNeverExposeInternalTextOrEmployeeOnlyMessagesIncludingNestedRoutes() throws Exception {
        UUID service = new ServiceRepository(fixtures).save(SampleData.getRandomizedServiceEntity());
        var areas = new AreaRepository(fixtures);
        UUID area = areas.save(SampleData.getRandomizedAreaEntity());
        areas.setServicesOnArea(area, List.of(service));
        var dashboards = new DashboardRepository(fixtures);
        UUID dashboard = dashboards.save("Privacy test");
        dashboards.settAreasOnDashboard(dashboard, area);
        UUID publicMessage = message(false, List.of(service));
        UUID privateMessage = message(true, List.of(service));
        message(true, List.of());

        for (String path : List.of("/OpsMessage", "/OpsMessage/" + publicMessage,
                "/OpsMessage/services?service_ids=" + service, "/Dashboard/" + dashboard,
                "/Dashboards/external/" + dashboard + "/messages", "/Dashboards/external/" + dashboard + "/services")) {
            HttpTester.Response response = get(path, false);
            assertEquals(200, response.getStatus(), response.getContent());
            assertTrue(response.getContent().contains("Public information"), response.getContent());
            assertFalse(response.getContent().contains("INTERNAL SECRET"), response.getContent());
            assertFalse(response.getContent().contains(privateMessage.toString()), response.getContent());
        }
        assertError(404, get("/OpsMessage/" + privateMessage, false));
        HttpTester.Response internal = get("/OpsMessage/" + privateMessage, true);
        assertEquals(200, internal.getStatus(), internal.getContent());
        assertTrue(internal.getContent().contains("INTERNAL SECRET"));
        assertEquals("private, no-store", internal.get("Cache-Control"));
        assertError(404, get("/OpsMessage/" + privateMessage, false));
    }

    private UUID message(boolean internalOnly, List<UUID> services) {
        return new OpsRepository(fixtures).save(new OpsMessageEntity()
                .setInternalHeader("INTERNAL SECRET header").setInternalText("INTERNAL SECRET body")
                .setExternalHeader("Public information").setExternalText("Public information body")
                .setOnlyShowForNavEmployees(internalOnly)
                .setStartTime(ZonedDateTime.now().minusHours(1)).setEndTime(ZonedDateTime.now().plusHours(1)), services);
    }

    @Test
    void emailNotificationsDoNotBypassInternalMessageRestrictions() {
        UUID service = new ServiceRepository(fixtures).save(SampleData.getRandomizedServiceEntity());
        var subscriptions = new SubscriptionRepository(fixtures);
        UUID subscriber = subscriptions.save(new SubscriptionEntity()
                .setEmail("test@example.org").setEmailVerified(true));
        subscriptions.setServicesOnSubscription(subscriber, List.of(service));
        var ops = new OpsRepository(fixtures);
        var notifications = new NotificationQueueHelper(fixtures);
        UUID internal = message(true, List.of(service));
        notifications.queueOpsMessageNotifications(ops.retrieveOne(internal).getKey(), List.of(service));
        assertEquals(0, new NotificationQueueRepository(fixtures).findPending(10).size());

        UUID publicMessage = message(false, List.of(service));
        OpsMessageEntity publicContent = ops.retrieveOne(publicMessage).getKey()
                .setExternalHeader(null).setExternalText(null);
        notifications.queueOpsMessageNotifications(publicContent, List.of(service));
        var pending = new NotificationQueueRepository(fixtures).findPending(10);
        assertEquals(1, pending.size());
        assertFalse(pending.getFirst().getBodyHtml().contains("INTERNAL SECRET"));
        assertFalse(pending.getFirst().getSubject().contains("INTERNAL SECRET"));
    }
}
