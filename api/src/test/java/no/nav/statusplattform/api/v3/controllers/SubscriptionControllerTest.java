package no.nav.statusplattform.api.v3.controllers;

import nav.statusplattform.core.entities.OtpVerificationEntity;
import nav.statusplattform.core.entities.SubscriptionEntity;
import nav.statusplattform.core.repositories.OtpRepository;
import nav.statusplattform.core.repositories.SampleData;
import nav.statusplattform.core.repositories.ServiceRepository;
import nav.statusplattform.core.repositories.SubscriptionRepository;
import nav.statusplattform.core.repositories.TestDataSource;
import no.nav.statusplattform.infrastructure.ApiRequestContext;
import org.actioncontroller.HttpRequestException;
import org.fluentjdbc.DbContext;
import org.fluentjdbc.DbContextConnection;
import org.fluentjdbc.DbTransaction;
import org.jsonbuddy.JsonArray;
import org.jsonbuddy.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SubscriptionControllerTest {
    private static final String EMAIL = "subscriber@example.org";
    private final DbContext dbContext = new DbContext();
    private final OtpRepository otpRepository = new OtpRepository(dbContext);
    private final SubscriptionRepository subscriptions = new SubscriptionRepository(dbContext);
    private final SubscriptionController controller = new SubscriptionController(dbContext, null);
    private DbContextConnection connection;
    private DbTransaction transaction;

    @BeforeEach
    void connect() {
        connection = dbContext.startConnection(TestDataSource.create());
        transaction = dbContext.ensureTransaction();
    }

    @AfterEach
    void disconnect() {
        ApiRequestContext.clear();
        transaction.close();
        connection.close();
    }

    private UUID otp(String email, boolean verified, ZonedDateTime expiresAt) {
        return otpRepository.save(new OtpVerificationEntity().setEmail(email).setOtpCode("123456")
                .setVerified(verified).setExpiresAt(expiresAt).setAttempts(0));
    }

    private JsonObject body(String email, UUID verificationToken) {
        return new JsonObject().put("email", email).put("serviceIds", new JsonArray())
                .put("verificationToken", verificationToken.toString()).put("isInternal", true);
    }

    private JsonObject verify(String code) {
        return controller.verifyOtp(new JsonObject().put("email", EMAIL).put("code", code));
    }

    @Test
    void verifiedOwnerCanCreateOnceAndInternalFlagDoesNotBypassVerification() {
        otp(EMAIL, false, ZonedDateTime.now().plusMinutes(10));
        JsonObject verified = verify("123456");
        UUID proof = UUID.fromString(verified.requiredString("verificationToken"));
        JsonObject created = controller.createSubscription(body(EMAIL, proof));
        UUID token = UUID.fromString(created.requiredString("unsubscribeToken"));

        SubscriptionEntity saved = subscriptions.findByUnsubscribeToken(token).orElseThrow();
        assertTrue(saved.isEmailVerified());
        assertFalse(saved.isInternal());
        assertThrows(HttpRequestException.class, () -> controller.createSubscription(body(EMAIL, proof)));
        assertThrows(HttpRequestException.class, () -> verify("123456"));
        assertEquals(EMAIL, controller.getSubscription(token).requiredString("email"));
        controller.updateSubscription(token, new JsonObject().put("serviceIds", new JsonArray()));
    }

    @Test
    void rejectsMissingRandomUnverifiedExpiredAndOtherEmailsProofs() {
        JsonObject missingProof = new JsonObject().put("email", EMAIL)
                .put("serviceIds", new JsonArray()).put("isInternal", true);
        assertThrows(RuntimeException.class, () -> controller.createSubscription(missingProof));

        for (UUID proof : List.of(
                UUID.randomUUID(),
                otp(EMAIL, false, ZonedDateTime.now().plusMinutes(10)),
                otp(EMAIL, true, ZonedDateTime.now().minusMinutes(1)),
                otp("other@example.org", true, ZonedDateTime.now().plusMinutes(10)))) {
            assertThrows(HttpRequestException.class, () -> controller.createSubscription(body(EMAIL, proof)));
        }
        assertTrue(subscriptions.findByEmail(EMAIL).isEmpty());
    }

    @Test
    void historicalVerificationDoesNotAuthorizeChangesOrRevealSubscriptionToken() {
        UUID serviceId = new ServiceRepository(dbContext).save(SampleData.getRandomizedServiceEntity());
        UUID id = subscriptions.save(new SubscriptionEntity().setEmail(EMAIL).setEmailVerified(true));
        subscriptions.setServicesOnSubscription(id, List.of(serviceId));
        otp(EMAIL, true, ZonedDateTime.now().plusMinutes(10));

        assertThrows(HttpRequestException.class,
                () -> controller.createSubscription(body(EMAIL, UUID.randomUUID())));
        assertEquals(List.of(serviceId), subscriptions.getServiceIdsForSubscription(id));
    }

    @Test
    void existingOwnerCanChangeServicesWithFreshProof() {
        UUID serviceId = new ServiceRepository(dbContext).save(SampleData.getRandomizedServiceEntity());
        UUID id = subscriptions.save(new SubscriptionEntity().setEmail(EMAIL).setEmailVerified(true));
        subscriptions.setServicesOnSubscription(id, List.of(serviceId));
        UUID token = subscriptions.retrieve(id).orElseThrow().getUnsubscribeToken();
        otp(EMAIL, false, ZonedDateTime.now().plusMinutes(10));
        UUID proof = UUID.fromString(verify("123456").requiredString("verificationToken"));

        JsonObject updated = controller.createSubscription(body(EMAIL, proof));
        assertEquals(token.toString(), updated.requiredString("unsubscribeToken"));
        assertTrue(subscriptions.getServiceIdsForSubscription(id).isEmpty());
    }

    @Test
    void proofRemainsBoundToEmailAndExpiresAfterVerification() {
        UUID proof = otp(EMAIL, true, ZonedDateTime.now().plusMinutes(10));
        assertThrows(HttpRequestException.class,
                () -> controller.createSubscription(body("other@example.org", proof)));

        dbContext.table("otp_verification").where("id", proof).update()
                .setField("expires_at", ZonedDateTime.now().minusSeconds(1)).execute();
        assertThrows(HttpRequestException.class, () -> controller.createSubscription(body(EMAIL, proof)));
    }

    @Test
    void limitsIncorrectOtpAttemptsAndRejectsExpiredCodes() {
        otp(EMAIL, false, ZonedDateTime.now().plusMinutes(10));
        for (int i = 0; i < 3; i++) {
            assertThrows(HttpRequestException.class, () -> verify("000000"));
        }
        assertThrows(HttpRequestException.class, () -> verify("123456"));
        otp("expired@example.org", false, ZonedDateTime.now().minusMinutes(1));
        assertThrows(HttpRequestException.class, () -> controller.verifyOtp(
                new JsonObject().put("email", "expired@example.org").put("code", "123456")));
    }
}
