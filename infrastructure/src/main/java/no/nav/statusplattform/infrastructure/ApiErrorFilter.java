package no.nav.statusplattform.infrastructure;

import com.google.gson.Gson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

public class ApiErrorFilter implements Filter {
    private static final Logger logger = LoggerFactory.getLogger(ApiErrorFilter.class);

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String requestId = UUID.randomUUID().toString();
        HttpServletResponse httpResponse = (HttpServletResponse) response;
        httpResponse.setHeader("X-Request-ID", requestId);
        HttpServletResponseWrapper errors = new HttpServletResponseWrapper(httpResponse) {
            @Override
            public void sendError(int status) throws IOException {
                writeError(this, status, requestId);
            }

            @Override
            public void sendError(int status, String message) throws IOException {
                sendError(status);
            }
        };
        try {
            chain.doFilter(request, errors);
        } catch (Exception e) {
            int status = statusFor(e);
            if (status == 500) {
                logger.error("API request failed, requestId={}", requestId, e);
            }
            if (!errors.isCommitted()) {
                writeError(errors, status, requestId);
            }
        }
    }

    private static int statusFor(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                if ("23505".equals(sql.getSQLState()) || "23503".equals(sql.getSQLState())
                        || "23506".equals(sql.getSQLState())) {
                    return 409;
                }
                if ("23502".equals(sql.getSQLState()) || "23514".equals(sql.getSQLState())
                        || "22001".equals(sql.getSQLState())) {
                    return 400;
                }
            }
        }
        return 500;
    }

    private static void writeError(HttpServletResponse response, int status, String requestId) throws IOException {
        response.resetBuffer();
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        if (status == 401) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        if (status == 429) {
            response.setHeader("Retry-After", "900");
        }
        String message = switch (status) {
            case 400 -> "Forespørselen inneholder ugyldige eller manglende verdier.";
            case 401 -> "Gyldig autentisering kreves.";
            case 403 -> "Du har ikke tilgang til denne operasjonen.";
            case 404 -> "Ressursen finnes ikke.";
            case 405 -> "HTTP-metoden er ikke tillatt.";
            case 409 -> "Forespørselen er i konflikt med eksisterende data.";
            case 429 -> "For mange forespørsler. Prøv igjen senere.";
            default -> "En intern feil oppstod.";
        };
        response.getWriter().write(new Gson().toJson(Map.of(
                "status", status, "message", message, "requestId", requestId)));
    }
}
