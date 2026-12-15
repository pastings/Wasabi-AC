package dev.wasabi.api;

/** Static access to the API for plugins that do not want to use the Bukkit ServicesManager. */
public final class WasabiProvider {

    private static volatile WasabiAPI api;

    private WasabiProvider() {
    }

    /** @throws IllegalStateException if Wasabi is not enabled */
    public static WasabiAPI get() {
        WasabiAPI a = api;
        if (a == null) throw new IllegalStateException("Wasabi is not enabled");
        return a;
    }

    public static boolean isAvailable() {
        return api != null;
    }

    public static void set(WasabiAPI instance) {
        api = instance;
    }
}
