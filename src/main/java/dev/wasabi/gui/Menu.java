package dev.wasabi.gui;

import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A small chest-menu helper: build a menu, attach an action to each slot, open it. Items cannot be taken out.
 * Every menu gets the Wasabi frame (black panes, green corners). Used by the staff hub, the report queue, the
 * replay flag log and the flag log. Main thread only.
 */
public final class Menu implements InventoryHolder {

    /** What a click does. */
    public interface Action {
        void click(Player who, ClickType type);
    }

    private final Inventory inventory;
    private final Map<Integer, Action> actions = new HashMap<Integer, Action>();
    private final int rows;

    public Menu(String title, int rows) {
        this.rows = Math.max(1, Math.min(6, rows));
        String t = Text.color(title.replace("{t}", "&8").replace("{m}", "&8"));
        t = Style.fmt(t);
        if (t.length() > 32) t = t.substring(0, 32);
        this.inventory = Bukkit.createInventory(this, this.rows * 9, t);
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    public int size() {
        return inventory.getSize();
    }

    /** Black panes around the edge with green corners. */
    public Menu frame() {
        ItemStack black = icon(Material.STAINED_GLASS_PANE, 15, " ");
        ItemStack green = icon(Material.STAINED_GLASS_PANE, 13, " ");
        for (int i = 0; i < inventory.getSize(); i++) {
            int r = i / 9, c = i % 9;
            boolean edge = r == 0 || r == rows - 1 || c == 0 || c == 8;
            boolean corner = (r == 0 || r == rows - 1) && (c == 0 || c == 8);
            if (edge) inventory.setItem(i, corner ? green : black);
        }
        return this;
    }

    public Menu set(int slot, ItemStack item, Action action) {
        if (slot < 0 || slot >= inventory.getSize()) return this;
        inventory.setItem(slot, item);
        if (action == null) actions.remove(slot);
        else actions.put(slot, action);
        return this;
    }

    public Menu open(Player p) {
        p.openInventory(inventory);
        return this;
    }

    /** The inner slots (inside the frame), row by row. */
    public int[] inner() {
        List<Integer> l = new ArrayList<Integer>();
        for (int r = 1; r < rows - 1; r++) for (int c = 1; c < 8; c++) l.add(r * 9 + c);
        int[] out = new int[l.size()];
        for (int i = 0; i < out.length; i++) out[i] = l.get(i);
        return out;
    }

    /** An item with a theme-formatted name and lore ({p} {a} {t} {v} {m} tokens). */
    public static ItemStack icon(Material m, int data, String name, String... lore) {
        return icon(m, data, name, Arrays.asList(lore));
    }

    public static ItemStack icon(Material m, int data, String name, List<String> lore) {
        ItemStack it = new ItemStack(m, 1, (short) data);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Style.fmt(name));
            if (lore != null && !lore.isEmpty()) {
                List<String> l = new ArrayList<String>();
                for (String s : lore) l.add(Style.fmt(s));
                meta.setLore(l);
            }
            it.setItemMeta(meta);
        }
        return it;
    }

    public static ItemStack head(String owner, String name, List<String> lore) {
        ItemStack it = icon(Material.SKULL_ITEM, 3, name, lore);
        SkullMeta sm = (SkullMeta) it.getItemMeta();
        sm.setOwner(owner);
        it.setItemMeta(sm);
        return it;
    }

    public static ItemStack amount(ItemStack it, int n) {
        it.setAmount(Math.max(1, Math.min(64, n)));
        return it;
    }

    /** Routes clicks to the actions. Register once. */
    public static final class Clicks implements org.bukkit.event.Listener {
        private final dev.wasabi.Wasabi plugin;

        public Clicks(dev.wasabi.Wasabi plugin) {
            this.plugin = plugin;
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onClick(InventoryClickEvent e) {
            if (!(e.getInventory().getHolder() instanceof Menu)) return;
            e.setCancelled(true);
            if (!(e.getWhoClicked() instanceof Player)) return;
            if (e.getRawSlot() < 0 || e.getRawSlot() >= e.getInventory().getSize()) return;
            Menu m = (Menu) e.getInventory().getHolder();
            Action a = m.actions.get(e.getRawSlot());
            if (a == null) return;
            final Player p = (Player) e.getWhoClicked();
            final ClickType type = e.getClick();
            // run next tick: opening or closing inventories inside the click event is unsafe in 1.8
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    p.playSound(p.getLocation(), org.bukkit.Sound.CLICK, 0.5f, 1.4f);
                    a.click(p, type);
                } catch (RuntimeException ex) {
                    plugin.getLog().error("Menu click by " + p.getName(), ex);
                }
            });
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onDrag(InventoryDragEvent e) {
            if (e.getInventory().getHolder() instanceof Menu) e.setCancelled(true);
        }
    }
}
