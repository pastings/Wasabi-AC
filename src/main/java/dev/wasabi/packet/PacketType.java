package dev.wasabi.packet;

import java.util.HashMap;
import java.util.Map;

/** Packets Wasabi understands, identified by their 1.8 NMS class simple name. */
public enum PacketType {
    FLYING, USE_ENTITY, ARM_ANIMATION, BLOCK_DIG, BLOCK_PLACE, ENTITY_ACTION, KEEP_ALIVE, TRANSACTION, HELD_ITEM_SLOT,
    WINDOW_CLICK, CLOSE_WINDOW, CUSTOM_PAYLOAD, CLIENT_COMMAND, SETTINGS, ABILITIES, TAB_COMPLETE, CHAT,
    STEER_VEHICLE, CREATIVE_SLOT, UPDATE_SIGN, RESOURCE_PACK_STATUS, SPECTATE, ENCHANT_ITEM,
    OUT_VELOCITY, OUT_EXPLOSION, OUT_POSITION, OUT_KEEP_ALIVE, OUT_TRANSACTION, OUT_OPEN_WINDOW, OUT_CLOSE_WINDOW,
    OUT_RESPAWN, OUT_BLOCK_CHANGE,
    UNKNOWN;

    private static final Map<String, PacketType> BY_NAME = new HashMap<String, PacketType>();

    static {
        BY_NAME.put("PacketPlayInFlying", FLYING);
        BY_NAME.put("PacketPlayInPosition", FLYING);
        BY_NAME.put("PacketPlayInLook", FLYING);
        BY_NAME.put("PacketPlayInPositionLook", FLYING);
        BY_NAME.put("PacketPlayInUseEntity", USE_ENTITY);
        BY_NAME.put("PacketPlayInArmAnimation", ARM_ANIMATION);
        BY_NAME.put("PacketPlayInBlockDig", BLOCK_DIG);
        BY_NAME.put("PacketPlayInBlockPlace", BLOCK_PLACE);
        BY_NAME.put("PacketPlayInEntityAction", ENTITY_ACTION);
        BY_NAME.put("PacketPlayInKeepAlive", KEEP_ALIVE);
        BY_NAME.put("PacketPlayInTransaction", TRANSACTION);
        BY_NAME.put("PacketPlayInHeldItemSlot", HELD_ITEM_SLOT);
        BY_NAME.put("PacketPlayInWindowClick", WINDOW_CLICK);
        BY_NAME.put("PacketPlayInCloseWindow", CLOSE_WINDOW);
        BY_NAME.put("PacketPlayInCustomPayload", CUSTOM_PAYLOAD);
        BY_NAME.put("PacketPlayInClientCommand", CLIENT_COMMAND);
        BY_NAME.put("PacketPlayInSettings", SETTINGS);
        BY_NAME.put("PacketPlayInAbilities", ABILITIES);
        BY_NAME.put("PacketPlayInTabComplete", TAB_COMPLETE);
        BY_NAME.put("PacketPlayInChat", CHAT);
        BY_NAME.put("PacketPlayInSteerVehicle", STEER_VEHICLE);
        BY_NAME.put("PacketPlayInSetCreativeSlot", CREATIVE_SLOT);
        BY_NAME.put("PacketPlayInUpdateSign", UPDATE_SIGN);
        BY_NAME.put("PacketPlayInResourcePackStatus", RESOURCE_PACK_STATUS);
        BY_NAME.put("PacketPlayInSpectate", SPECTATE);
        BY_NAME.put("PacketPlayInEnchantItem", ENCHANT_ITEM);
        BY_NAME.put("PacketPlayOutEntityVelocity", OUT_VELOCITY);
        BY_NAME.put("PacketPlayOutExplosion", OUT_EXPLOSION);
        BY_NAME.put("PacketPlayOutPosition", OUT_POSITION);
        BY_NAME.put("PacketPlayOutKeepAlive", OUT_KEEP_ALIVE);
        BY_NAME.put("PacketPlayOutTransaction", OUT_TRANSACTION);
        BY_NAME.put("PacketPlayOutOpenWindow", OUT_OPEN_WINDOW);
        BY_NAME.put("PacketPlayOutCloseWindow", OUT_CLOSE_WINDOW);
        BY_NAME.put("PacketPlayOutRespawn", OUT_RESPAWN);
        BY_NAME.put("PacketPlayOutBlockChange", OUT_BLOCK_CHANGE);
    }

    private static final ClassValue<PacketType> CACHE = new ClassValue<PacketType>() {
        @Override
        protected PacketType computeValue(Class<?> type) {
            PacketType t = BY_NAME.get(type.getSimpleName());
            return t == null ? UNKNOWN : t;
        }
    };

    public static PacketType of(Class<?> c) {
        return CACHE.get(c);
    }

    public boolean isOutbound() {
        return name().startsWith("OUT_");
    }
}
