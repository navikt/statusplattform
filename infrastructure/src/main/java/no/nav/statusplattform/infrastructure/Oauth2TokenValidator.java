package no.nav.statusplattform.infrastructure;

import com.google.gson.Gson;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.RemoteJWKSet;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSKeySelector;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletRequest;
import javax.servlet.http.HttpServletRequest;
import java.net.MalformedURLException;
import java.net.URL;
import java.text.ParseException;
import java.util.Arrays;
import java.util.HashSet;

public class Oauth2TokenValidator {
    private static final Logger logger = LoggerFactory.getLogger(Oauth2TokenValidator.class);
    // TODO: Replace w/AppConfig
    private String remoteJWKUrl = System.getenv("AZURE_OPENID_CONFIG_JWKS_URI");
    // TODO: Replace w/AppConfig
    private String configIssuer = System.getenv("AZURE_OPENID_CONFIG_ISSUER");
    private String expectedAudience = System.getenv("AZURE_APP_CLIENT_ID");
    private JWKSource<SecurityContext> keySource;
    public static final String AUTHORIZATION_HEADER = "authorization";

    public Oauth2TokenValidator() {
    }

    public Oauth2TokenValidator(String configIssuer, String expectedAudience, JWKSource<SecurityContext> keySource) {
        this.configIssuer = configIssuer;
        this.expectedAudience = expectedAudience;
        this.keySource = keySource;
    }

    public JWTClaimsSet  validateTokenAndGetClaims(ServletRequest request) {
        try {
            return doValidateAndGetClaims(readAccessTokenFromHeader(request));
        } catch (Exception e) {
            return null;
        }
    }

    public JWTClaimsSet doValidateAndGetClaims(String accessToken) throws BadJOSEException, ParseException, JOSEException, MalformedURLException {
        if (configIssuer == null || configIssuer.isBlank()
                || expectedAudience == null || expectedAudience.isBlank()) {
            throw new IllegalStateException("JWT issuer and audience must be configured");
        }
        // The access token to validate, typically submitted with a HTTP header like
        // Authorization: Bearer eyJraWQiOiJDWHVwIiwidHlwIjoiYXQrand0IiwiYWxnIjoi...


        // Create a JWT processor for the access tokens
        ConfigurableJWTProcessor<SecurityContext> jwtProcessor =
                new DefaultJWTProcessor<>();

        // Set the required "typ" header "at+jwt" for access tokens issued by the
        // Connect2id server, may not be set by other servers
        jwtProcessor.setJWSTypeVerifier(
                new DefaultJOSEObjectTypeVerifier<>(new JOSEObjectType("JWT")));

        // The public RSA keys to validate the signatures will be sourced from the
        // OAuth 2.0 server's JWK set, published at a well-known URL. The RemoteJWKSet
        // object caches the retrieved keys to speed up subsequent look-ups and can
        // also handle key-rollover
        JWKSource<SecurityContext> verificationKeys = keySource != null
                ? keySource : new RemoteJWKSet<>(new URL(remoteJWKUrl));

        // The expected JWS algorithm of the access tokens (agreed out-of-band)
        JWSAlgorithm expectedJWSAlg = JWSAlgorithm.RS256;

        // Configure the JWT processor with a key selector to feed matching public
        // RSA keys sourced from the JWK set URL
        JWSKeySelector<SecurityContext> keySelector =
                new JWSVerificationKeySelector<>(expectedJWSAlg, verificationKeys);

        jwtProcessor.setJWSKeySelector(keySelector);

        // Set the required JWT claims for access tokens issued by the Connect2id
        // server, may differ with other servers
        jwtProcessor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<SecurityContext>(
                expectedAudience,
                new JWTClaimsSet.Builder().issuer(configIssuer).build(),
                new HashSet<>(Arrays.asList("sub", "iat", "exp"))));

        // Process the token
        SecurityContext ctx = null; // optional context parameter, not required here
        return jwtProcessor.process(accessToken, ctx);
    }

    private String readAccessTokenFromHeader(ServletRequest request){

        String oboTokenString = ((HttpServletRequest) request).getHeader(AUTHORIZATION_HEADER);
        if (oboTokenString == null || oboTokenString.isEmpty()) {
            return null;
        }
        if (oboTokenString.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return oboTokenString.substring(7).trim();
        }
        Gson g = new Gson();
        OBOtoken oboToken = g.fromJson(oboTokenString,OBOtoken.class);

        return oboToken.getAccess_token();

    }
}
