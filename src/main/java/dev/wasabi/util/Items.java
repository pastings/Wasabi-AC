package dev.wasabi.util;

import org.bukkit.Material;

/** Legacy item id helpers for 1.8. */
public final class Items {

    private Items() {
    }

    public static boolean isSword(int id) {
        return id == 267 || id == 268 || id == 272 || id == 276 || id == 283;
    }

    @SuppressWarnings("deprecation")
    public static boolean isEdible(int id) {
        Material m = Material.getMaterial(id);
        return m != null && m.isEdible();
    }

    public static boolean isDrinkablePotion(int id, int data) {
        return id == 373 && (data & 16384) == 0;
    }

    /**
     * Whether right-clicking with this item makes a 1.8 client start "using" it (blocking, eating, drinking, drawing).
     */
    public static boolean startsUsing(int id, int data, int foodLevel, boolean creative, boolean hasArrows) {
        if (isSword(id)) return true;
        if (id == 261) return creative || hasArrows;
        if (id == 335) return true; // milk
        if (isDrinkablePotion(id, data)) return true;
        if (isEdible(id)) return !creative && (foodLevel < 20 || id == 322);
        return false;
    }

    public static boolean isFoodOrDrink(int id, int data) {
        return isEdible(id) || id == 335 || isDrinkablePotion(id, data);
    }

    @SuppressWarnings("deprecation")
    public static boolean isBlock(int id) {
        Material m = Material.getMaterial(id);
        return m != null && m.isBlock();
    }
}
