package no.nav.statusplattform.infrastructure;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class Oauth2TokenValidatorTest {
    private static final String ISSUER = "https://issuer.example.test";
    private static final String AUDIENCE = "status-api";
    private static RSAKey signingKey;

    @BeforeAll
    static void generateKey() throws Exception {
        signingKey = new RSAKeyGenerator(2048).keyID("test-key").generate();
    }

    private Oauth2TokenValidator validator(String audience) {
        return new Oauth2TokenValidator(ISSUER, audience,
                (selector, context) -> List.of(signingKey.toPublicJWK()));
    }

    private JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().issuer(ISSUER).audience(AUDIENCE).subject("test-client")
                .issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)));
    }

    private String sign(JWTClaimsSet claims, RSAKey key) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT).keyID("test-key").build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    @Test
    void acceptsTokenForThisApi() throws Exception {
        JWTClaimsSet validated = validator(AUDIENCE)
                .doValidateAndGetClaims(sign(claims().build(), signingKey));
        assertEquals(List.of(AUDIENCE), validated.getAudience());
    }

    @Test
    void rejectsWrongOrMissingAudience() throws Exception {
        for (String audience : new String[]{"another-api", null}) {
            String token = sign(claims().audience(audience).build(), signingKey);
            assertThrows(BadJOSEException.class, () -> validator(AUDIENCE).doValidateAndGetClaims(token));
        }
    }

    @Test
    void rejectsWrongIssuerExpiredTokenAndWrongSignature() throws Exception {
        String wrongIssuer = sign(claims().issuer("https://other.example.test").build(), signingKey);
        String expired = sign(claims().expirationTime(Date.from(Instant.now().minusSeconds(120)))
                .build(), signingKey);
        String wrongSignature = sign(claims().build(), new RSAKeyGenerator(2048).generate());

        for (String token : List.of(wrongIssuer, expired, wrongSignature)) {
            assertThrows(BadJOSEException.class, () -> validator(AUDIENCE).doValidateAndGetClaims(token));
        }
    }

    @Test
    void failsClosedWithoutConfiguredAudience() throws Exception {
        String token = sign(claims().build(), signingKey);
        for (String audience : new String[]{null, ""}) {
            assertThrows(IllegalStateException.class, () -> validator(audience).doValidateAndGetClaims(token));
        }
    }
}
