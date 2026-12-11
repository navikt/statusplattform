package no.nav.statusplattform.infrastructure;

import com.nimbusds.jwt.JWTClaimsSet;
import org.eclipse.jetty.ee8.nested.Authentication;
import org.eclipse.jetty.ee8.nested.Request;
import org.eclipse.jetty.ee8.security.UserAuthentication;
import org.eclipse.jetty.security.UserIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import javax.security.auth.Subject;
import javax.security.sasl.AuthenticationException;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.Principal;
import java.text.ParseException;
import java.util.List;


public class AuthenticationFilter implements Filter {


    private static final Logger logger = LoggerFactory.getLogger(AuthenticationFilter.class);
    private static String SWAGGER_API_KEY_HEADERNAME = "Apikey";
    // TODO: Replace w/AppConfig
    private static String SWAGGER_API_KEY= System.getenv("swagger-api-key");
    private final Oauth2TokenValidator oauth2TokenValidator;
    private final String apiKey;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        ApiRequestContext.clear();
        try {
            authenticate((HttpServletRequest) request, (HttpServletResponse) response, chain);
        } finally {
            ApiRequestContext.clear();
            MDC.clear();
        }
    }

    private void authenticate(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if(validateSwaggerAuthentication(request)){
            ApiRequestContext.allowInternalAccess();
            response.setHeader("Cache-Control", "private, no-store");
            chain.doFilter(request, response);
            return;
        }

        // Subscription endpoints are open for external users (OTP + unsubscribe token auth)
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if(path.equals("/Subscription") || path.startsWith("/Subscription/")){
            response.setHeader("Cache-Control", "no-store");
            chain.doFilter(request, response);
            return;
        }

        JWTClaimsSet jwtTokenClaims = oauth2TokenValidator.validateTokenAndGetClaims(request);
        boolean protectedOperation = !List.of("GET", "HEAD", "OPTIONS").contains(request.getMethod())
                || isTeamCatalogPath(path);
        if(jwtTokenClaims == null && (protectedOperation
                || request.getHeader(Oauth2TokenValidator.AUTHORIZATION_HEADER) != null)){
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        if(jwtTokenClaims != null){
            try {
                StatusplattformRestPrincipal principal = createPortalPrincipalFromAdClaims(jwtTokenClaims);
                Authentication authenticationForUser = new UserAuthentication("user", createUserIdentity(principal));
                Request.getBaseRequest(request).setAuthentication(authenticationForUser);
                ApiRequestContext.allowInternalAccess();
                response.setHeader("Cache-Control", "private, no-store");
            }
            catch (ParseException | AuthenticationException e) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }

        }
        chain.doFilter(request, response);
    }

    // Team catalog responses contain employee identities and must never be anonymous.
    private static boolean isTeamCatalogPath(String path) {
        return path.equals("/teams") || path.startsWith("/teams/");
    }

    private boolean validateSwaggerAuthentication(ServletRequest request) {
        String apikey = ((HttpServletRequest) request).getHeader(SWAGGER_API_KEY_HEADERNAME);
        return apiKey != null && !apiKey.isBlank() && apiKey.equals(apikey);
    }

    @Override
    public void init(FilterConfig filterConfig) {

    }

    @Override
    public void destroy() {

    }
    public AuthenticationFilter(){
        this(new Oauth2TokenValidator(), SWAGGER_API_KEY);
    }

    public AuthenticationFilter(Oauth2TokenValidator oauth2TokenValidator, String apiKey) {
        this.oauth2TokenValidator = oauth2TokenValidator;
        this.apiKey = apiKey;
    }
    public StatusplattformRestPrincipal createPortalPrincipalFromAdClaims(JWTClaimsSet jwtTokenClaims) throws ParseException, AuthenticationException {
        String DEFAULT_ACCESS = "defaultaccess";
        if(DEFAULT_ACCESS.equals(jwtTokenClaims.getStringClaim("scp"))){
            return new StatusplattformRestPrincipal(jwtTokenClaims.getStringClaim("name"), null);
        }
        List<String> roles = jwtTokenClaims.getStringListClaim("roles");
        if(roles != null && roles.contains("access_as_application")){
            return new StatusplattformRestPrincipal("application_access", "application_access");

        }
        else throw new AuthenticationException("Jwt claims does not cointain user, or application access");
    }

    private UserIdentity createUserIdentity(Principal principal) {
        Subject subject = new Subject();
        subject.getPrincipals().add(principal);
        return UserIdentity.from(subject, principal);
    }
}
