package no.nav.statusplattform.api.v3.controllers;

import no.nav.statusplattform.api.Helpers.EmailService;
import no.nav.statusplattform.api.Helpers.SubscriptionControllerHelper;
import org.actioncontroller.GET;
import org.actioncontroller.POST;
import org.actioncontroller.PUT;
import org.actioncontroller.PathParam;
import org.actioncontroller.HttpRequestException;
import org.apache.commons.validator.routines.EmailValidator;
import org.actioncontroller.json.JsonBody;
import org.fluentjdbc.DbContext;
import org.jsonbuddy.JsonObject;

import java.util.UUID;
import java.util.List;
import java.util.function.Supplier;

public class SubscriptionController {

    private final SubscriptionControllerHelper subscriptionControllerHelper;

    public SubscriptionController(DbContext dbContext, EmailService emailService) {
        this.subscriptionControllerHelper = new SubscriptionControllerHelper(dbContext, emailService);
    }

    @POST("/Subscription/SendOtp")
    @JsonBody
    public JsonObject sendOtp(@JsonBody JsonObject body) {
        String email = email(body);
        return subscriptionControllerHelper.sendOtp(email);
    }

    @POST("/Subscription/VerifyOtp")
    @JsonBody
    public JsonObject verifyOtp(@JsonBody JsonObject body) {
        String email = email(body);
        String code = input(() -> body.requiredString("code"));
        if (!code.matches("[0-9]{6}")) {
            throw new HttpRequestException(400, "Koden må ha seks sifre");
        }
        return subscriptionControllerHelper.verifyOtp(email, code);
    }

    @POST("/Subscription")
    @JsonBody
    public JsonObject createSubscription(@JsonBody JsonObject body) {
        String email = email(body);
        List<UUID> serviceIds = serviceIds(body);
        UUID verificationToken = input(() -> UUID.fromString(body.requiredString("verificationToken")));
        return subscriptionControllerHelper.createSubscription(email, serviceIds, verificationToken);
    }

    @GET("/Subscription/Unsubscribe/:token")
    @JsonBody
    public JsonObject unsubscribe(@PathParam("token") UUID token) {
        return subscriptionControllerHelper.unsubscribe(token);
    }

    @GET("/Subscription/:token")
    @JsonBody
    public JsonObject getSubscription(@PathParam("token") UUID token) {
        return subscriptionControllerHelper.getSubscription(token);
    }

    @PUT("/Subscription/:token")
    @JsonBody
    public JsonObject updateSubscription(@PathParam("token") UUID token, @JsonBody JsonObject body) {
        List<UUID> serviceIds = serviceIds(body);
        return subscriptionControllerHelper.updateSubscription(token, serviceIds);
    }

    private String email(JsonObject body) {
        String email = input(() -> body.requiredString("email"));
        if (email.length() > 255 || !EmailValidator.getInstance().isValid(email)) {
            throw new HttpRequestException(400, "Ugyldig e-postadresse");
        }
        return email;
    }

    private List<UUID> serviceIds(JsonObject body) {
        return input(() -> body.requiredArray("serviceIds").strings().stream().map(UUID::fromString).toList());
    }

    private <T> T input(Supplier<T> read) {
        try {
            return read.get();
        } catch (RuntimeException e) {
            throw new HttpRequestException(400, "Ugyldige eller manglende felt");
        }
    }
}
