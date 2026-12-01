package no.nav.statusplattform.infrastructure;

import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;

public class RedirectHandler extends Handler.Abstract {
    private final String contextPath;
    private final String target;

    public RedirectHandler(String contextPath, String target) {
        this.contextPath = contextPath;
        this.target = target;
    }

    @Override
    public boolean handle(Request request, Response response, Callback callback) {
        if (!request.getHttpURI().getPath().equals(contextPath)) {
            return false;
        }
        Response.sendRedirect(request, response, callback, target);
        return true;
    }
}
