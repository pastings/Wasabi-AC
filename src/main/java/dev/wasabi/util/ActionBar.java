package dev.wasabi.util;

import dev.wasabi.packet.NMS;
import org.bukkit.entity.Player;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * 1.8 action bar messages (chat packet position 2). The 1.8 Bukkit API has no action bar method, so the packet is
 * built by reflection. If that fails once, action bars are silently skipped from then on (callers always have a
 * chat fallback for anything important); the failure itself is reported once through the returned flag.
 */
public final class ActionBar {

    private static Constructor<?> packetCtor;
    private static Method serialize;
    private static volatile boolean failed;

    private ActionBar() {
    }

    /** @return false if action bars are unavailable on this server */
    public static boolean send(Player p, String legacyText) {
        if (failed) return false;
        try {
            if (packetCtor == null) {
                Class<?> component = NMS.nms("IChatBaseComponent");
                Class<?> serializer = NMS.nms("IChatBaseComponent$ChatSerializer");
                serialize = serializer.getMethod("a", String.class);
                packetCtor = NMS.nms("PacketPlayOutChat").getConstructor(component, byte.class);
            }
            Object comp = serialize.invoke(null, "{\"text\":\"" + Text.json(legacyText) + "\"}");
            NMS.sendPacket(p, packetCtor.newInstance(comp, (byte) 2));
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            failed = true;
            return false;
        }
    }

    public static boolean isAvailable() {
        return !failed;
    }
}
