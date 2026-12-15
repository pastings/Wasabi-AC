package dev.wasabi.util;

import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Clickable / hoverable chat lines for players (Spigot chat components), plain text for the console. Falls back
 * to plain text if the server has no component support.
 */
public final class Chat {

    private static volatile boolean componentsSupported = true;

    private Chat() {
    }

    /**
     * @param legacy  the already coloured line
     * @param hover   coloured hover text (lines separated by \n), or null
     * @param command command to run (or suggest) on click, or null
     * @param suggest true: put the command into the chat box instead of running it
     */
    public static void send(CommandSender to, String legacy, String hover, String command, boolean suggest) {
        if (!(to instanceof Player) || (hover == null && command == null) || !componentsSupported) {
            to.sendMessage(legacy);
            return;
        }
        BaseComponent[] parts = TextComponent.fromLegacyText(legacy);
        HoverEvent he = hover == null ? null : new HoverEvent(HoverEvent.Action.SHOW_TEXT, TextComponent.fromLegacyText(hover));
        ClickEvent ce = command == null ? null : new ClickEvent(suggest ? ClickEvent.Action.SUGGEST_COMMAND : ClickEvent.Action.RUN_COMMAND, command);
        for (BaseComponent b : parts) {
            if (he != null) b.setHoverEvent(he);
            if (ce != null) b.setClickEvent(ce);
        }
        try {
            ((Player) to).spigot().sendMessage(parts);
        } catch (UnsupportedOperationException | NoSuchMethodError e) {
            componentsSupported = false;
            to.sendMessage(legacy);
        }
    }

    /** A line that opens a web page on click (players); the console gets the line with the address. */
    public static void link(CommandSender to, String legacy, String hover, String url) {
        if (!(to instanceof Player) || !componentsSupported) {
            to.sendMessage(legacy);
            return;
        }
        BaseComponent[] parts = TextComponent.fromLegacyText(legacy);
        HoverEvent he = hover == null ? null : new HoverEvent(HoverEvent.Action.SHOW_TEXT, TextComponent.fromLegacyText(hover));
        ClickEvent ce = new ClickEvent(ClickEvent.Action.OPEN_URL, url);
        for (BaseComponent b : parts) {
            if (he != null) b.setHoverEvent(he);
            b.setClickEvent(ce);
        }
        try {
            ((Player) to).spigot().sendMessage(parts);
        } catch (UnsupportedOperationException | NoSuchMethodError e) {
            componentsSupported = false;
            to.sendMessage(legacy);
        }
    }

    /** Sends pre-built components (players) or their plain text (console). */
    public static void send(CommandSender to, BaseComponent[] parts) {
        if (to instanceof Player && componentsSupported) {
            try {
                ((Player) to).spigot().sendMessage(parts);
                return;
            } catch (UnsupportedOperationException | NoSuchMethodError e) {
                componentsSupported = false;
            }
        }
        to.sendMessage(TextComponent.toLegacyText(parts));
    }

    /** One clickable segment. */
    public static TextComponent part(String legacy, String hover, String command, boolean suggest) {
        TextComponent t = new TextComponent(TextComponent.fromLegacyText(legacy));
        if (hover != null) t.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, TextComponent.fromLegacyText(hover)));
        if (command != null) t.setClickEvent(new ClickEvent(suggest ? ClickEvent.Action.SUGGEST_COMMAND : ClickEvent.Action.RUN_COMMAND, command));
        return t;
    }

    public static boolean supported() {
        return componentsSupported;
    }
}
