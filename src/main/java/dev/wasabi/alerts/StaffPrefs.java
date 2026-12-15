package dev.wasabi.alerts;

import dev.wasabi.Wasabi;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Per-staff preferences that survive restarts ({@code staff-preferences.yml}). The main one is how much of Wasabi
 * reaches a staff member's chat, so busy minigame servers do not drown staff in alerts:
 * <ul>
 * <li>ALL: every alert in chat (and the HUD ticker).</li>
 * <li>ESCALATED: only escalated alerts and reports in chat; everything else on the HUD ticker.</li>
 * <li>NONE: nothing in chat except reports in one line; everything on the HUD ticker.</li>
 * </ul>
 * Main thread only.
 */
public final class StaffPrefs {

    public enum ChatLevel {
        ALL("All alerts in chat"), ESCALATED("Only escalated alerts in chat"), NONE("No alerts in chat (HUD only)");

        public final String label;

        ChatLevel(String label) {
            this.label = label;
        }

        public ChatLevel next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    private final Wasabi plugin;
    private final File file;
    private final Map<UUID, ChatLevel> chat = new HashMap<UUID, ChatLevel>();

    public StaffPrefs(Wasabi plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "staff-preferences.yml");
    }

    public void load() {
        chat.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        if (y.getConfigurationSection("chat-level") == null) return;
        for (String k : y.getConfigurationSection("chat-level").getKeys(false)) {
            try {
                chat.put(UUID.fromString(k), ChatLevel.valueOf(y.getString("chat-level." + k)));
            } catch (IllegalArgumentException e) {
                plugin.getLog().warn("staff-preferences.yml: ignoring " + k + " (" + e.getMessage() + ")");
            }
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, ChatLevel> e : chat.entrySet()) y.set("chat-level." + e.getKey(), e.getValue().name());
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLog().error("Saving staff-preferences.yml", e);
        }
    }

    public ChatLevel chatLevel(UUID id) {
        ChatLevel l = chat.get(id);
        if (l != null) return l;
        try {
            return ChatLevel.valueOf(plugin.getConfiguration().str("alerts.chat-default", "ALL").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ChatLevel.ALL;
        }
    }

    public ChatLevel cycleChatLevel(UUID id) {
        ChatLevel n = chatLevel(id).next();
        chat.put(id, n);
        save();
        return n;
    }

    public void setChatLevel(UUID id, ChatLevel l) {
        chat.put(id, l);
        save();
    }
}
