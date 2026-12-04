package no.nav.statusplattform.infrastructure;

/** Request-local permissions and transaction policy, cleared by AuthenticationFilter. */
public final class ApiRequestContext {
    private static final ThreadLocal<ApiRequestContext> CURRENT = ThreadLocal.withInitial(ApiRequestContext::new);
    private boolean internalAccess;
    private boolean commitClientError;

    private ApiRequestContext() {
    }

    public static boolean canReadInternalMessages() {
        return CURRENT.get().internalAccess;
    }

    public static void allowInternalAccess() {
        CURRENT.get().internalAccess = true;
    }

    public static void commitClientError() {
        CURRENT.get().commitClientError = true;
    }

    public static boolean shouldCommitClientError() {
        return CURRENT.get().commitClientError;
    }

    public static void clear() {
        CURRENT.remove();
    }
}
