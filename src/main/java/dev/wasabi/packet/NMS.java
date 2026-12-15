package dev.wasabi.packet;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Minimal reflective bridge to CraftBukkit / NMS for 1.8 (v1_8_R3). Nothing here is compiled against server
 * internals, so Wasabi only needs the Bukkit API at compile time. All handles are resolved once at startup;
 * {@link #init()} reports a descriptive error if the server is not a compatible 1.8 build.
 */
public final class NMS {

    private static String nmsPackage;
    private static String obcPackage;
    private static Method craftPlayerGetHandle;
    private static Method craftEntityGetHandle;
    private static Field playerConnectionField;
    private static Field networkManagerField;
    private static Field channelField;
    private static Field pingField;
    private static Method sendPacketMethod;
    private static Constructor<?> transactionCtor;
    private static Field entityWidthField;
    private static Field entityLengthField;
    private static Method itemStackGetItem;
    private static Method itemStackGetData;
    private static Method itemGetId;
    private static Field itemStackTagField;
    private static Field itemStackCountField;
    private static final Map<Class<?>, Method[]> BLOCK_POS_METHODS = new ConcurrentHashMap<Class<?>, Method[]>();
    private static Method bufReadableBytes, bufReaderIndex, bufGetByte;

    private NMS() {
    }

    public static String getVersion() {
        return nmsPackage == null ? "unknown" : nmsPackage.substring(nmsPackage.lastIndexOf('.') + 1);
    }

    public static void init() throws ReflectiveOperationException {
        String craftServer = Bukkit.getServer().getClass().getPackage().getName(); // org.bukkit.craftbukkit.v1_8_R3
        String version = craftServer.substring(craftServer.lastIndexOf('.') + 1);
        obcPackage = craftServer;
        nmsPackage = "net.minecraft.server." + version;
        Class<?> craftPlayer = Class.forName(obcPackage + ".entity.CraftPlayer");
        Class<?> craftEntity = Class.forName(obcPackage + ".entity.CraftEntity");
        craftPlayerGetHandle = craftPlayer.getMethod("getHandle");
        craftEntityGetHandle = craftEntity.getMethod("getHandle");
        Class<?> entityPlayer = nms("EntityPlayer");
        Class<?> entity = nms("Entity");
        Class<?> playerConnection = nms("PlayerConnection");
        Class<?> networkManager = nms("NetworkManager");
        Class<?> packet = nms("Packet");
        playerConnectionField = field(entityPlayer, "playerConnection", playerConnection);
        networkManagerField = field(playerConnection, "networkManager", networkManager);
        channelField = fieldBySimpleName(networkManager, "channel", "Channel");
        pingField = entityPlayer.getField("ping");
        sendPacketMethod = playerConnection.getMethod("sendPacket", packet);
        transactionCtor = nms("PacketPlayOutTransaction").getConstructor(int.class, short.class, boolean.class);
        entityWidthField = entity.getField("width");
        entityLengthField = entity.getField("length");
        Class<?> itemStack = nms("ItemStack");
        Class<?> item = nms("Item");
        itemStackGetItem = itemStack.getMethod("getItem");
        itemStackGetData = itemStack.getMethod("getData");
        itemGetId = item.getMethod("getId", item);
        itemStackTagField = fieldBySimpleName(itemStack, "tag", "NBTTagCompound");
        itemStackCountField = field(itemStack, "count", int.class);
        Class<?> byteBuf = Class.forName("io.netty.buffer.ByteBuf", false, packet.getClassLoader());
        bufReadableBytes = byteBuf.getMethod("readableBytes");
        bufReaderIndex = byteBuf.getMethod("readerIndex");
        bufGetByte = byteBuf.getMethod("getByte", int.class);
    }

    public static Class<?> nms(String name) throws ClassNotFoundException {
        return Class.forName(nmsPackage + "." + name);
    }

    private static Field field(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            for (Field f : owner.getDeclaredFields()) {
                if (f.getType() == type) {
                    f.setAccessible(true);
                    return f;
                }
            }
            throw e;
        }
    }

    private static Field fieldBySimpleName(Class<?> owner, String name, String typeSimpleName) throws NoSuchFieldException {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            for (Field f : owner.getDeclaredFields()) {
                if (f.getType().getSimpleName().equals(typeSimpleName)) {
                    f.setAccessible(true);
                    return f;
                }
            }
            throw e;
        }
    }

    public static Object handle(Player p) throws ReflectiveOperationException {
        return craftPlayerGetHandle.invoke(p);
    }

    /** Returns the player's Netty channel (as Object; typed access happens through reflection only). */
    public static Object getChannel(Player p) throws ReflectiveOperationException {
        Object conn = playerConnectionField.get(handle(p));
        if (conn == null) return null;
        Object nm = networkManagerField.get(conn);
        return nm == null ? null : channelField.get(nm);
    }

    /** The server's smoothed keep-alive ping. Safe to read from any thread (plain int field). */
    public static int getPing(Player p) {
        try {
            return pingField.getInt(handle(p));
        } catch (ReflectiveOperationException e) {
            return -1;
        }
    }

    public static void sendPacket(Player p, Object packet) throws ReflectiveOperationException {
        Object conn = playerConnectionField.get(handle(p));
        if (conn != null) sendPacketMethod.invoke(conn, packet);
    }

    public static Object newTransaction(int windowId, short action, boolean accepted) throws ReflectiveOperationException {
        return transactionCtor.newInstance(windowId, action, accepted);
    }

    /** Entity hitbox size {width, height} straight from the NMS entity. Main thread only. */
    public static float[] entitySize(Entity e) {
        try {
            Object h = craftEntityGetHandle.invoke(e);
            return new float[]{entityWidthField.getFloat(h), entityLengthField.getFloat(h)};
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }

    public static int itemId(Object nmsStack) {
        if (nmsStack == null) return 0;
        try {
            Object item = itemStackGetItem.invoke(nmsStack);
            return item == null ? 0 : (Integer) itemGetId.invoke(null, item);
        } catch (ReflectiveOperationException e) {
            return 0;
        }
    }

    public static int itemData(Object nmsStack) {
        if (nmsStack == null) return 0;
        try {
            return (Integer) itemStackGetData.invoke(nmsStack);
        } catch (ReflectiveOperationException e) {
            return 0;
        }
    }

    public static int itemCount(Object nmsStack) {
        if (nmsStack == null) return 0;
        try {
            return itemStackCountField.getInt(nmsStack);
        } catch (IllegalAccessException e) {
            return 0;
        }
    }

    /**
     * Walks the item's NBT tree and returns a complexity score (one per tag, plus string/array payload size).
     * Stops early and returns Integer.MAX_VALUE once the budget or the depth limit is exceeded, so a malicious
     * deeply nested tag cannot itself be used to stall the thread.
     */
    public static int nbtComplexity(Object nmsStack, int budget, int maxDepth) {
        if (nmsStack == null) return 0;
        try {
            Object tag = itemStackTagField.get(nmsStack);
            if (tag == null) return 0;
            int[] counter = {0};
            if (!walk(tag, counter, budget, 0, maxDepth)) return Integer.MAX_VALUE;
            return counter[0];
        } catch (IllegalAccessException e) {
            return 0;
        }
    }

    private static boolean walk(Object tag, int[] counter, int budget, int depth, int maxDepth) throws IllegalAccessException {
        if (tag == null) return true;
        if (depth > maxDepth) return false;
        counter[0]++;
        if (counter[0] > budget) return false;
        FieldCache fc = FieldCache.of(tag.getClass());
        for (Field f : fc.assignable(Map.class)) {
            Map<?, ?> m = (Map<?, ?>) f.get(tag);
            if (m == null) continue;
            counter[0] += m.size();
            if (counter[0] > budget) return false;
            for (Object child : m.values()) if (!walk(child, counter, budget, depth + 1, maxDepth)) return false;
        }
        for (Field f : fc.assignable(List.class)) {
            List<?> l = (List<?>) f.get(tag);
            if (l == null) continue;
            counter[0] += l.size();
            if (counter[0] > budget) return false;
            for (Object child : l) if (!walk(child, counter, budget, depth + 1, maxDepth)) return false;
        }
        for (Field f : fc.assignable(String.class)) {
            String s = (String) f.get(tag);
            if (s != null) counter[0] += s.length() / 32;
        }
        for (Field f : fc.assignable(Object.class)) {
            if (f.getType().isArray()) {
                Object arr = f.get(tag);
                if (arr != null) counter[0] += Array.getLength(arr) / 64;
            }
        }
        return counter[0] <= budget;
    }

    /** Reads {x, y, z} from an NMS BlockPosition (BaseBlockPosition#getX/getY/getZ). */
    public static boolean blockPos(Object bp, int[] out) {
        if (bp == null) return false;
        Method[] m = BLOCK_POS_METHODS.get(bp.getClass());
        try {
            if (m == null) {
                m = new Method[]{bp.getClass().getMethod("getX"), bp.getClass().getMethod("getY"), bp.getClass().getMethod("getZ")};
                BLOCK_POS_METHODS.put(bp.getClass(), m);
            }
            out[0] = (Integer) m[0].invoke(bp);
            out[1] = (Integer) m[1].invoke(bp);
            out[2] = (Integer) m[2].invoke(bp);
            return true;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    public static int readableBytes(Object buf) {
        if (buf == null) return 0;
        try {
            return (Integer) bufReadableBytes.invoke(buf);
        } catch (ReflectiveOperationException e) {
            return 0;
        }
    }

    /** Decodes a VarInt-prefixed UTF-8 string at the buffer's reader index without consuming it. */
    public static String peekString(Object buf, int maxLength) {
        if (buf == null) return null;
        try {
            int idx = (Integer) bufReaderIndex.invoke(buf);
            int readable = (Integer) bufReadableBytes.invoke(buf);
            int end = idx + readable;
            int len = 0, shift = 0, pos = idx;
            while (true) {
                if (pos >= end || shift > 28) return null;
                byte b = (Byte) bufGetByte.invoke(buf, pos++);
                len |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            if (len < 0 || len > maxLength * 4 || pos + len > end) return null;
            byte[] bytes = new byte[len];
            for (int i = 0; i < len; i++) bytes[i] = (Byte) bufGetByte.invoke(buf, pos + i);
            String s = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            return s.length() > maxLength ? s.substring(0, maxLength) : s;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /** Names of the enum constants held in a Set (used for teleport relative flags). */
    public static boolean setContains(Object set, String enumName) {
        if (!(set instanceof Collection)) return false;
        for (Object o : (Collection<?>) set) {
            if (o instanceof Enum && ((Enum<?>) o).name().equals(enumName)) return true;
        }
        return false;
    }
}
