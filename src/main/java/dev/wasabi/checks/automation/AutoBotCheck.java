package dev.wasabi.checks.automation;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;

import java.util.List;
import java.util.Locale;

/**
 * Headless bot clients: the vanilla client always sends its client settings and the MC|Brand plugin message right
 * after joining. Optionally flags configured client brands (empty by default).
 */
public final class AutoBotCheck extends Check implements MoveCheck {

    private static final class State {
        boolean checked;
        boolean brandChecked;
    }

    public AutoBotCheck() {
        super("AutoBot", CheckCategory.AUTOMATION, "Bot clients that skip vanilla handshake packets", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        if (!s.brandChecked && d.brand != null) {
            s.brandChecked = true;
            List<String> blocked = getSettings().getStringList("flagged-brands");
            String brand = d.brand.toLowerCase(Locale.ROOT);
            for (String b : blocked) {
                if (!b.isEmpty() && brand.contains(b.toLowerCase(Locale.ROOT))) {
                    flag(d, "client brand '" + d.brand + "'");
                    break;
                }
            }
        }
        if (s.checked || d.ticksSinceJoin < optInt("grace-ticks", 600)) return;
        s.checked = true;
        if (!d.settingsReceived && d.brand == null) flag(d, "no client settings and no brand after " + d.ticksSinceJoin + " ticks");
        else if (!d.settingsReceived) flag(d, 0.5, "no client settings after " + d.ticksSinceJoin + " ticks");
        else if (d.brand == null) flag(d, 0.5, "no client brand after " + d.ticksSinceJoin + " ticks");
    }
}
