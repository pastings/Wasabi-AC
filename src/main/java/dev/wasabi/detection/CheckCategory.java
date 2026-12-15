package dev.wasabi.detection;

/** Detection categories; also the config sub-sections under "checks". */
public enum CheckCategory {
    MOVEMENT("Movement"),
    COMBAT("Combat"),
    WORLD("World"),
    PACKET("Packets"),
    INVENTORY("Inventory"),
    CHAT("Chat"),
    AUTOMATION("Automation"),
    PROTECTION("World Protection");

    private final String display;

    CheckCategory(String display) {
        this.display = display;
    }

    public String getDisplay() {
        return display;
    }

    public String configKey() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
