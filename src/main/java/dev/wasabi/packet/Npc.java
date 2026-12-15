package dev.wasabi.packet;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.UUID;

/**
 * A client-side fake player ("NPC") that exists only as packets sent to chosen viewers. The server never adds it
 * to a world, so it cannot be hit, pushed or seen by anyone else, and it costs nothing when nobody watches it.
 * Used by replays (a ghost of the recorded player) and by the KillAura bot check.
 * <p>
 * Built with v1_8_R3 classes through reflection: EntityPlayer for the entity, PlayerInfo / NamedEntitySpawn to
 * spawn it, EntityTeleport + HeadRotation to move it, Animation for arm swings, EntityMetadata for sneaking and
 * skin layers, Camera to view through its eyes. {@link #available()} reports whether all of that resolved.
 * Every method must be called on the main thread.
 */
public final class Npc {

    private static boolean resolved, failed;
    private static String failure;
    private static Class<?> gameProfileClass, propertyClass;
    private static Constructor<?> gameProfileCtor, propertyCtor, interactManagerCtor, entityPlayerCtor, infoCtor, spawnCtor,
            teleportCtor, headCtor, animationCtor, metadataCtor, destroyCtor, cameraCtor, equipmentCtor;
    private static Method asNmsCopy;
    private static Method getServer, getWorldHandle, setLocation, getId, getDataWatcher, watch, setSneaking, getProperties,
            propertiesPut, craftPlayerProfile, setInvisible;
    private static Object addAction, removeAction;
    private static Class<?> entityPlayerClass;

    private final Object entity;
    private final int id;
    private final String name;
    private double x, y, z;
    private float yaw, pitch;

    private Npc(Object entity, int id, String name) {
        this.entity = entity;
        this.id = id;
        this.name = name;
    }

    /** True when every reflective handle resolved (resolving on first use). */
    public static synchronized boolean available() {
        if (!resolved && !failed) resolve();
        return resolved;
    }

    public static String failure() {
        return failure;
    }

    private static void resolve() {
        try {
            Class<?> craftServer = Bukkit.getServer().getClass();
            getServer = craftServer.getMethod("getServer");
            Class<?> craftWorld = Class.forName(craftServer.getPackage().getName() + ".CraftWorld");
            getWorldHandle = craftWorld.getMethod("getHandle");
            ClassLoader cl = craftServer.getClassLoader();
            gameProfileClass = Class.forName("com.mojang.authlib.GameProfile", true, cl);
            propertyClass = Class.forName("com.mojang.authlib.properties.Property", true, cl);
            gameProfileCtor = gameProfileClass.getConstructor(UUID.class, String.class);
            propertyCtor = propertyClass.getConstructor(String.class, String.class, String.class);
            getProperties = gameProfileClass.getMethod("getProperties");
            propertiesPut = Class.forName("com.google.common.collect.Multimap", true, cl).getMethod("put", Object.class, Object.class);
            craftPlayerProfile = Class.forName(craftServer.getPackage().getName() + ".entity.CraftPlayer").getMethod("getProfile");

            Class<?> minecraftServer = NMS.nms("MinecraftServer");
            Class<?> world = NMS.nms("World");
            Class<?> worldServer = NMS.nms("WorldServer");
            Class<?> entity = NMS.nms("Entity");
            Class<?> entityHuman = NMS.nms("EntityHuman");
            entityPlayerClass = NMS.nms("EntityPlayer");
            Class<?> interactManager = NMS.nms("PlayerInteractManager");
            interactManagerCtor = interactManager.getConstructor(world);
            entityPlayerCtor = entityPlayerClass.getConstructor(minecraftServer, worldServer, gameProfileClass, interactManager);
            setLocation = entity.getMethod("setLocation", double.class, double.class, double.class, float.class, float.class);
            getId = entity.getMethod("getId");
            getDataWatcher = entity.getMethod("getDataWatcher");
            setSneaking = entity.getMethod("setSneaking", boolean.class);
            setInvisible = entity.getMethod("setInvisible", boolean.class);
            watch = NMS.nms("DataWatcher").getMethod("watch", int.class, Object.class);

            Class<?> info = NMS.nms("PacketPlayOutPlayerInfo");
            Class<?> action = NMS.nms("PacketPlayOutPlayerInfo$EnumPlayerInfoAction");
            infoCtor = info.getConstructor(action, Array.newInstance(entityPlayerClass, 0).getClass());
            for (Object c : action.getEnumConstants()) {
                String n = ((Enum<?>) c).name();
                if (n.equals("ADD_PLAYER")) addAction = c;
                if (n.equals("REMOVE_PLAYER")) removeAction = c;
            }
            spawnCtor = NMS.nms("PacketPlayOutNamedEntitySpawn").getConstructor(entityHuman);
            teleportCtor = NMS.nms("PacketPlayOutEntityTeleport").getConstructor(entity);
            headCtor = NMS.nms("PacketPlayOutEntityHeadRotation").getConstructor(entity, byte.class);
            animationCtor = NMS.nms("PacketPlayOutAnimation").getConstructor(entity, int.class);
            metadataCtor = NMS.nms("PacketPlayOutEntityMetadata").getConstructor(int.class, NMS.nms("DataWatcher"), boolean.class);
            destroyCtor = NMS.nms("PacketPlayOutEntityDestroy").getConstructor(int[].class);
            cameraCtor = NMS.nms("PacketPlayOutCamera").getConstructor(entity);
            equipmentCtor = NMS.nms("PacketPlayOutEntityEquipment").getConstructor(int.class, int.class, NMS.nms("ItemStack"));
            asNmsCopy = Class.forName(craftServer.getPackage().getName() + ".inventory.CraftItemStack")
                    .getMethod("asNMSCopy", org.bukkit.inventory.ItemStack.class);
            if (addAction == null || removeAction == null) throw new NoSuchFieldException("EnumPlayerInfoAction");
            resolved = true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            failed = true;
            failure = e.toString();
        }
    }

    /**
     * Creates an NPC (not yet shown to anyone).
     *
     * @param skinOf an online player whose skin the NPC wears, or null for the default skin
     */
    public static Npc create(World world, String name, Player skinOf, Object skinProperty) throws ReflectiveOperationException {
        if (!available()) throw new ReflectiveOperationException("NPC packets unavailable: " + failure);
        Object server = getServer.invoke(Bukkit.getServer());
        Object ws = getWorldHandle.invoke(world);
        String n = name.length() > 16 ? name.substring(0, 16) : name;
        Object profile = gameProfileCtor.newInstance(UUID.randomUUID(), n);
        Object texture = skinProperty != null ? skinProperty : (skinOf != null ? textures(skinOf) : null);
        if (texture != null) propertiesPut.invoke(getProperties.invoke(profile), "textures", texture);
        Object manager = interactManagerCtor.newInstance(ws);
        Object ep = entityPlayerCtor.newInstance(server, ws, profile, manager);
        int id = (Integer) getId.invoke(ep);
        Object dw = getDataWatcher.invoke(ep);
        watch.invoke(dw, 10, (byte) 127); // all skin layers (hat, jacket, sleeves, trousers)
        return new Npc(ep, id, n);
    }

    /** The "textures" property of an online player's profile (to keep after they leave), or null. */
    public static Object textures(Player p) {
        if (!available()) return null;
        try {
            Object profile = craftPlayerProfile.invoke(p);
            Collection<?> c = (Collection<?>) Class.forName("com.google.common.collect.Multimap", true, profile.getClass().getClassLoader())
                    .getMethod("get", Object.class).invoke(getProperties.invoke(profile), "textures");
            for (Object o : c) return o;
            return null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    public int getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public double getX() {
        return x;
    }

    public double getY() {
        return y;
    }

    public double getZ() {
        return z;
    }

    /** Sends the tab-list entry (needed for the skin) and the spawn packet. Call {@link #hideFromTab} a bit later. */
    public void show(Player viewer, double px, double py, double pz, float pyaw, float ppitch) throws ReflectiveOperationException {
        setPos(px, py, pz, pyaw, ppitch);
        Object arr = Array.newInstance(entityPlayerClass, 1);
        Array.set(arr, 0, entity);
        NMS.sendPacket(viewer, infoCtor.newInstance(addAction, arr));
        NMS.sendPacket(viewer, spawnCtor.newInstance(entity));
        NMS.sendPacket(viewer, headCtor.newInstance(entity, angle(pyaw)));
        NMS.sendPacket(viewer, metadataCtor.newInstance(id, getDataWatcher.invoke(entity), true));
    }

    /** Removes the tab-list entry; the spawned entity stays (and keeps its skin). */
    public void hideFromTab(Player viewer) throws ReflectiveOperationException {
        Object arr = Array.newInstance(entityPlayerClass, 1);
        Array.set(arr, 0, entity);
        NMS.sendPacket(viewer, infoCtor.newInstance(removeAction, arr));
    }

    private void setPos(double px, double py, double pz, float pyaw, float ppitch) throws ReflectiveOperationException {
        x = px;
        y = py;
        z = pz;
        yaw = pyaw;
        pitch = ppitch;
        setLocation.invoke(entity, px, py, pz, pyaw, ppitch);
    }

    /** Moves the NPC (absolute teleport; the client interpolates it like any other player). */
    public void move(Player viewer, double px, double py, double pz, float pyaw, float ppitch) throws ReflectiveOperationException {
        setPos(px, py, pz, pyaw, ppitch);
        NMS.sendPacket(viewer, teleportCtor.newInstance(entity));
        NMS.sendPacket(viewer, headCtor.newInstance(entity, angle(pyaw)));
    }

    /**
     * Shows an item in one equipment slot: 0 hand, 1 boots, 2 leggings, 3 chestplate, 4 helmet.
     * A null or AIR item clears the slot.
     */
    public void equip(Player viewer, int slot, org.bukkit.inventory.ItemStack item) throws ReflectiveOperationException {
        Object nms = item == null || item.getType() == org.bukkit.Material.AIR ? null : asNmsCopy.invoke(null, item);
        NMS.sendPacket(viewer, equipmentCtor.newInstance(id, slot, nms));
    }

    public void swing(Player viewer) throws ReflectiveOperationException {
        NMS.sendPacket(viewer, animationCtor.newInstance(entity, 0));
    }

    /** Hurt flash (animation 1), used to mark the moment of a flag. */
    public void hurt(Player viewer) throws ReflectiveOperationException {
        NMS.sendPacket(viewer, animationCtor.newInstance(entity, 1));
    }

    public void sneak(Player viewer, boolean sneaking) throws ReflectiveOperationException {
        setSneaking.invoke(entity, sneaking);
        NMS.sendPacket(viewer, metadataCtor.newInstance(id, getDataWatcher.invoke(entity), true));
    }

    public void invisible(Player viewer, boolean invisible) throws ReflectiveOperationException {
        setInvisible.invoke(entity, invisible);
        NMS.sendPacket(viewer, metadataCtor.newInstance(id, getDataWatcher.invoke(entity), true));
    }

    /** Looks through the NPC's eyes (the viewer should be in spectator mode). */
    public void camera(Player viewer) throws ReflectiveOperationException {
        NMS.sendPacket(viewer, cameraCtor.newInstance(entity));
    }

    /** Returns the viewer's camera to themself. */
    public static void resetCamera(Player viewer) throws ReflectiveOperationException {
        if (!available()) return;
        NMS.sendPacket(viewer, cameraCtor.newInstance(NMS.handle(viewer)));
    }

    public void destroy(Player viewer) throws ReflectiveOperationException {
        NMS.sendPacket(viewer, destroyCtor.newInstance((Object) new int[]{id}));
        hideFromTab(viewer);
    }

    private static byte angle(float deg) {
        return (byte) (int) (deg * 256.0F / 360.0F);
    }
}
