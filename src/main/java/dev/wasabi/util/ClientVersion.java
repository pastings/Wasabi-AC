package dev.wasabi.util;

import dev.wasabi.Wasabi;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;

/**
 * Client protocol version through ViaVersion, when it is installed (soft dependency, used by reflection so Wasabi
 * runs without it). Without ViaVersion every client of a 1.8.8 server is a 1.8.x client (protocol 47).
 */
public final class ClientVersion {

    private static final String[] API_CLASSES = {"com.viaversion.viaversion.api.Via", "us.myles.ViaVersion.api.Via"};
    private static volatile boolean warned;

    private ClientVersion() {
    }

    /** Main thread. Returns 47 when ViaVersion is absent or cannot be queried. */
    public static int protocol(Wasabi plugin, Player p) {
        Plugin via = plugin.getServer().getPluginManager().getPlugin("ViaVersion");
        if (via == null || !via.isEnabled()) return 47;
        for (String name : API_CLASSES) {
            try {
                Class<?> c = Class.forName(name, true, via.getClass().getClassLoader());
                Object api = c.getMethod("getAPI").invoke(null);
                Method m = api.getClass().getMethod("getPlayerVersion", java.util.UUID.class);
                m.setAccessible(true);
                Object v = m.invoke(api, p.getUniqueId());
                return v instanceof Number ? ((Number) v).intValue() : 47;
            } catch (ClassNotFoundException e) {
                // try the next package name (ViaVersion 4+ moved the API)
            } catch (ReflectiveOperationException | RuntimeException e) {
                if (!warned) {
                    warned = true;
                    plugin.getLog().error("Could not read the client version from ViaVersion; treating clients as 1.8", e);
                }
                return 47;
            }
        }
        if (!warned) {
            warned = true;
            plugin.getLog().warn("ViaVersion is installed but its API was not found; treating every client as 1.8");
        }
        return 47;
    }
}
