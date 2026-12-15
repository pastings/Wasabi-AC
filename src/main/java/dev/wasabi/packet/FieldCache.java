package dev.wasabi.packet;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reflective field access grouped by field type, in declaration order (superclass fields first, statics excluded).
 * Reading packet fields "by the n-th double / n-th int" keeps Wasabi independent of obfuscated field names.
 */
public final class FieldCache {

    private static final ClassValue<FieldCache> CACHE = new ClassValue<FieldCache>() {
        @Override
        protected FieldCache computeValue(Class<?> type) {
            return new FieldCache(type);
        }
    };

    private final Map<Class<?>, List<Field>> byType = new HashMap<Class<?>, List<Field>>();
    private final Map<String, List<Field>> bySimpleName = new HashMap<String, List<Field>>();
    private final Map<String, Field> byName = new HashMap<String, Field>();

    private FieldCache(Class<?> type) {
        List<Class<?>> chain = new ArrayList<Class<?>>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) chain.add(c);
        Collections.reverse(chain);
        for (Class<?> c : chain) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                } catch (RuntimeException e) {
                    continue;
                }
                List<Field> l = byType.get(f.getType());
                if (l == null) byType.put(f.getType(), l = new ArrayList<Field>());
                l.add(f);
                String sn = f.getType().getSimpleName();
                List<Field> l2 = bySimpleName.get(sn);
                if (l2 == null) bySimpleName.put(sn, l2 = new ArrayList<Field>());
                l2.add(f);
                if (!byName.containsKey(f.getName())) byName.put(f.getName(), f);
            }
        }
    }

    public static FieldCache of(Class<?> c) {
        return CACHE.get(c);
    }

    private Field nth(Class<?> type, int index) {
        List<Field> l = byType.get(type);
        if (l == null || index >= l.size()) throw new IllegalStateException("No field #" + index + " of type " + type.getSimpleName());
        return l.get(index);
    }

    public int count(Class<?> type) {
        List<Field> l = byType.get(type);
        return l == null ? 0 : l.size();
    }

    public double getDouble(Object o, int i) throws IllegalAccessException {
        return nth(double.class, i).getDouble(o);
    }

    public float getFloat(Object o, int i) throws IllegalAccessException {
        return nth(float.class, i).getFloat(o);
    }

    public int getInt(Object o, int i) throws IllegalAccessException {
        return nth(int.class, i).getInt(o);
    }

    public short getShort(Object o, int i) throws IllegalAccessException {
        return nth(short.class, i).getShort(o);
    }

    public boolean getBoolean(Object o, int i) throws IllegalAccessException {
        return nth(boolean.class, i).getBoolean(o);
    }

    public String getString(Object o, int i) throws IllegalAccessException {
        return (String) nth(String.class, i).get(o);
    }

    /** n-th field whose declared type has the given simple name (e.g. "BlockPosition", "ItemStack"). */
    public Object getBySimpleName(Object o, String simpleName, int i) throws IllegalAccessException {
        List<Field> l = bySimpleName.get(simpleName);
        if (l == null || i >= l.size()) return null;
        return l.get(i).get(o);
    }

    public boolean hasSimpleName(String simpleName) {
        return bySimpleName.containsKey(simpleName);
    }

    public Object getByName(Object o, String name) throws IllegalAccessException {
        Field f = byName.get(name);
        return f == null ? null : f.get(o);
    }

    public Field fieldByName(String name) {
        return byName.get(name);
    }

    /** All fields assignable to the given type, in order. */
    public List<Field> assignable(Class<?> type) {
        List<Field> out = new ArrayList<Field>();
        for (Map.Entry<Class<?>, List<Field>> e : byType.entrySet()) {
            if (type.isAssignableFrom(e.getKey())) out.addAll(e.getValue());
        }
        return out;
    }

    /** First enum-typed field whose enum class simple name contains the fragment. */
    public Enum<?> getEnum(Object o, String fragment) throws IllegalAccessException {
        for (Map.Entry<String, List<Field>> e : bySimpleName.entrySet()) {
            if (e.getKey().contains(fragment)) {
                Field f = e.getValue().get(0);
                if (f.getType().isEnum()) return (Enum<?>) f.get(o);
            }
        }
        return null;
    }
}
