package no.nav.statusplattform.infrastructure;

import org.eclipse.jetty.ee8.webapp.WebAppContext;
import org.eclipse.jetty.util.resource.Resource;
import org.eclipse.jetty.util.resource.ResourceFactory;

import java.io.File;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;

public class ClasspathWebAppContext extends WebAppContext {
    public ClasspathWebAppContext(String contextPath, String baseResourcePath) {
        setContextPath(contextPath);
        ResourceFactory resourceFactory = ResourceFactory.of(this);
        URL baseUrl = ClasspathWebAppContext.class.getResource(baseResourcePath);
        if (baseUrl == null) {
            throw new IllegalArgumentException("Missing resource directory " + baseResourcePath);
        }
        URI uri = toURI(baseUrl);
        Resource base = resourceFactory.newResource(uri);
        if (uri.getScheme().equalsIgnoreCase("file")) {
            File resourceSrc = new File(uri.getPath().replace("/target/classes/", "/src/main/resources/"));
            if (resourceSrc.exists()) {
                setBaseResource(resourceFactory.newResource(resourceSrc.toPath()));
                this.getInitParams().put("org.eclipse.jetty.servlet.Default.useFileMappedBuffer", "false");
            } else {
                setBaseResource(base);
            }
        } else {
            setBaseResource(base);
        }

    }

    private static URI toURI(URL url) {
        try {
            return url.toURI();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
