package dev.wasabi.packet;

/**
 * Converts 1.8 NMS packet objects into {@link WrappedPacket} / {@link OutPacket} values using {@link FieldCache}
 * (field order by type) so no obfuscated field names are hard-coded.
 */
public final class PacketReader {

    private final int nbtBudget;
    private final int nbtDepth;
    private final int[] pos = new int[3];

    public PacketReader(int nbtBudget, int nbtDepth) {
        this.nbtBudget = nbtBudget;
        this.nbtDepth = nbtDepth;
    }

    /** Parses an inbound packet. Throws on structural surprises; the caller logs and lets the packet pass. */
    public void read(Object p, WrappedPacket w) throws ReflectiveOperationException {
        FieldCache fc = FieldCache.of(p.getClass());
        switch (w.type) {
            case FLYING:
                w.hasPos = fc.getBoolean(p, 1);
                w.hasLook = fc.getBoolean(p, 2);
                w.onGround = fc.getBoolean(p, 0);
                if (w.hasPos) {
                    w.x = fc.getDouble(p, 0);
                    w.y = fc.getDouble(p, 1);
                    w.z = fc.getDouble(p, 2);
                }
                if (w.hasLook) {
                    w.yaw = fc.getFloat(p, 0);
                    w.pitch = fc.getFloat(p, 1);
                }
                break;
            case USE_ENTITY: {
                w.entityId = fc.getInt(p, 0);
                Enum<?> a = fc.getEnum(p, "EnumEntityUseAction");
                w.action = a == null ? "INVALID" : a.name();
                Object vec = fc.getBySimpleName(p, "Vec3D", 0);
                if (vec != null) {
                    FieldCache vc = FieldCache.of(vec.getClass());
                    w.hasHitVec = true;
                    w.hitX = vc.getDouble(vec, 0);
                    w.hitY = vc.getDouble(vec, 1);
                    w.hitZ = vc.getDouble(vec, 2);
                }
                break;
            }
            case BLOCK_DIG: {
                Object bp = fc.getBySimpleName(p, "BlockPosition", 0);
                w.hasBlock = NMS.blockPos(bp, pos);
                w.blockX = pos[0];
                w.blockY = pos[1];
                w.blockZ = pos[2];
                Enum<?> dir = fc.getEnum(p, "EnumDirection");
                w.face = dir == null ? -1 : dir.ordinal();
                Enum<?> dig = fc.getEnum(p, "EnumPlayerDigType");
                w.action = dig == null ? "INVALID" : dig.name();
                break;
            }
            case BLOCK_PLACE: {
                Object bp = fc.getBySimpleName(p, "BlockPosition", 0);
                w.hasBlock = NMS.blockPos(bp, pos);
                w.blockX = pos[0];
                w.blockY = pos[1];
                w.blockZ = pos[2];
                w.face = fc.getInt(p, 0);
                w.cursorX = fc.getFloat(p, 0);
                w.cursorY = fc.getFloat(p, 1);
                w.cursorZ = fc.getFloat(p, 2);
                readItem(fc.getBySimpleName(p, "ItemStack", 0), w);
                break;
            }
            case ENTITY_ACTION: {
                w.entityId = fc.getInt(p, 0);
                Enum<?> a = fc.getEnum(p, "EnumPlayerAction");
                w.action = a == null ? "INVALID" : a.name();
                w.actionData = fc.count(int.class) > 1 ? fc.getInt(p, 1) : 0;
                break;
            }
            case KEEP_ALIVE:
                w.intValue = fc.getInt(p, 0);
                break;
            case TRANSACTION:
                w.windowId = fc.getInt(p, 0);
                w.actionNumber = fc.getShort(p, 0);
                w.accepted = fc.getBoolean(p, 0);
                break;
            case HELD_ITEM_SLOT:
                w.slot = fc.getInt(p, 0);
                break;
            case WINDOW_CLICK:
                w.windowId = fc.getInt(p, 0);
                w.slot = fc.getInt(p, 1);
                w.button = fc.getInt(p, 2);
                w.actionNumber = fc.getShort(p, 0);
                w.mode = fc.getInt(p, 3);
                readItem(fc.getBySimpleName(p, "ItemStack", 0), w);
                break;
            case CLOSE_WINDOW:
                w.windowId = fc.getInt(p, 0);
                break;
            case CUSTOM_PAYLOAD: {
                w.text = fc.getString(p, 0);
                Object buf = fc.getBySimpleName(p, "PacketDataSerializer", 0);
                w.payloadSize = NMS.readableBytes(buf);
                if ("MC|Brand".equals(w.text)) w.brand = NMS.peekString(buf, 64);
                break;
            }
            case CLIENT_COMMAND: {
                Enum<?> e = fc.getEnum(p, "EnumClientCommand");
                w.action = e == null ? "INVALID" : e.name();
                break;
            }
            case SETTINGS:
                w.text = fc.getString(p, 0);
                w.viewDistance = fc.getInt(p, 0);
                w.skinParts = fc.count(int.class) > 1 ? fc.getInt(p, 1) : 0;
                break;
            case ABILITIES:
                w.abilityInvulnerable = fc.getBoolean(p, 0);
                w.abilityFlying = fc.getBoolean(p, 1);
                w.abilityCanFly = fc.getBoolean(p, 2);
                w.abilityInstabuild = fc.getBoolean(p, 3);
                w.flySpeed = fc.getFloat(p, 0);
                w.walkSpeed = fc.getFloat(p, 1);
                break;
            case TAB_COMPLETE:
            case CHAT:
                w.text = fc.getString(p, 0);
                break;
            case STEER_VEHICLE:
                w.strafe = fc.getFloat(p, 0);
                w.forward = fc.getFloat(p, 1);
                w.jump = fc.getBoolean(p, 0);
                w.unmount = fc.getBoolean(p, 1);
                break;
            case CREATIVE_SLOT:
                w.slot = fc.getInt(p, 0);
                readItem(fc.getBySimpleName(p, "ItemStack", 0), w);
                break;
            case UPDATE_SIGN: {
                Object bp = fc.getBySimpleName(p, "BlockPosition", 0);
                w.hasBlock = NMS.blockPos(bp, pos);
                w.blockX = pos[0];
                w.blockY = pos[1];
                w.blockZ = pos[2];
                for (java.lang.reflect.Field f : fc.assignable(Object[].class)) {
                    Object[] lines = (Object[]) f.get(p);
                    if (lines == null) continue;
                    w.signLines = lines.length;
                    int max = 0;
                    for (Object line : lines) {
                        if (line == null) continue;
                        String s = componentText(line);
                        if (s.length() > max) max = s.length();
                    }
                    w.maxSignLineLength = max;
                }
                break;
            }
            case ENCHANT_ITEM:
                w.windowId = fc.getInt(p, 0);
                w.button = fc.getInt(p, 1);
                break;
            default:
                break;
        }
    }

    private void readItem(Object stack, WrappedPacket w) {
        if (stack == null) return;
        w.hasItem = true;
        w.itemId = NMS.itemId(stack);
        w.itemData = NMS.itemData(stack);
        w.itemAmount = NMS.itemCount(stack);
        w.nbtComplexity = NMS.nbtComplexity(stack, nbtBudget, nbtDepth);
    }

    /** Parses an outbound packet into the reusable {@link OutPacket}. */
    private static volatile java.lang.reflect.Method getText;

    /** Plain text of an IChatBaseComponent (getText()); falls back to toString() if the method is missing. */
    static String componentText(Object component) throws ReflectiveOperationException {
        java.lang.reflect.Method m = getText;
        if (m == null || !m.getDeclaringClass().isInstance(component)) {
            try {
                m = component.getClass().getMethod("getText");
            } catch (NoSuchMethodException e) {
                return String.valueOf(component);
            }
            getText = m;
        }
        Object r = m.invoke(component);
        return r == null ? "" : r.toString();
    }

    public void readOut(Object p, OutPacket o) throws ReflectiveOperationException {
        FieldCache fc = FieldCache.of(p.getClass());
        switch (o.type) {
            case OUT_VELOCITY:
                o.entityId = fc.getInt(p, 0);
                o.vx = fc.getInt(p, 1) / 8000.0D;
                o.vy = fc.getInt(p, 2) / 8000.0D;
                o.vz = fc.getInt(p, 3) / 8000.0D;
                break;
            case OUT_EXPLOSION:
                o.vx = fc.getFloat(p, 1);
                o.vy = fc.getFloat(p, 2);
                o.vz = fc.getFloat(p, 3);
                break;
            case OUT_POSITION: {
                o.x = fc.getDouble(p, 0);
                o.y = fc.getDouble(p, 1);
                o.z = fc.getDouble(p, 2);
                o.yaw = fc.getFloat(p, 0);
                o.pitch = fc.getFloat(p, 1);
                Object flags = null;
                for (java.lang.reflect.Field f : fc.assignable(java.util.Set.class)) {
                    flags = f.get(p);
                    break;
                }
                o.relX = NMS.setContains(flags, "X");
                o.relY = NMS.setContains(flags, "Y");
                o.relZ = NMS.setContains(flags, "Z");
                break;
            }
            case OUT_KEEP_ALIVE:
                o.intValue = fc.getInt(p, 0);
                break;
            case OUT_TRANSACTION:
                o.windowId = fc.getInt(p, 0);
                o.actionNumber = fc.getShort(p, 0);
                break;
            case OUT_OPEN_WINDOW:
                o.windowId = fc.getInt(p, 0);
                o.intValue = fc.count(int.class) > 1 ? fc.getInt(p, 1) : 0;
                break;
            case OUT_CLOSE_WINDOW:
                o.windowId = fc.getInt(p, 0);
                break;
            case OUT_BLOCK_CHANGE: {
                Object bp = fc.getBySimpleName(p, "BlockPosition", 0);
                if (NMS.blockPos(bp, pos)) {
                    o.blockX = pos[0];
                    o.blockY = pos[1];
                    o.blockZ = pos[2];
                }
                break;
            }
            default:
                break;
        }
    }
}
