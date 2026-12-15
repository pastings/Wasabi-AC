package dev.wasabi.checks.combat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.ml.CombatData;
import dev.wasabi.ml.CombatFeatures;
import dev.wasabi.ml.EvidenceRule;
import dev.wasabi.ml.GradientBoosting;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Learned combat model. During fights (an attack in the last {@code combat-ms} with the target
 * within 6 blocks) every tick's rotation, aim error, clicks and mouse-step alignment are collected; each full window
 * of {@code window-ticks} combat ticks becomes one feature vector ({@link CombatFeatures}).
 * <p>
 * Every window is recorded for training ({@link CombatData}) and scored by the loaded model. With
 * {@code decision: evidence} (default, for models that carry an {@link EvidenceRule}) the calibrated evidence of every
 * window is added up and the check flags when it passes the level chosen during training; with
 * {@code decision: windows} it flags when {@code min-windows} of the last {@code windows} windows score at or above the
 * threshold. Without a model it only records and never flags.
 */
public final class CombatModelCheck extends Check implements MoveCheck {

    private static final class State {
        CombatFeatures features;
        final TargetView view = new TargetView();
        final boolean[] recent = new boolean[16];
        final double[] scores = new double[16];
        int index, filled;
        /** Accumulated evidence (CUSUM) and the model it belongs to. */
        double evidence;
        GradientBoosting evidenceModel;
    }

    public CombatModelCheck() {
        super("CombatModel", CheckCategory.COMBAT, "Fights a model trained on this server's labelled fights scores as cheating", false);
        type('A', "Model", "The learned model scores several fight windows in a row above its threshold");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        CombatData data = plugin.getCombatData();
        if (data == null) return;
        State s = state(d);
        int window = Math.max(20, Math.min(200, optInt("window-ticks", 40)));
        if (s.features == null || s.features.window() != window) s.features = new CombatFeatures(window);
        long now = System.currentTimeMillis();
        if (!r.hasLook || r.ticksSinceTeleport < 3 || now - d.lastAttackTime > optInt("combat-ms", 800) || d.sensitivity.isCinematic()
                || d.gameMode == 1 || d.gameMode == 3 || d.insideVehicle || !d.legacyClient()) {
            s.features.reset();
            s.view.clear();
            return;
        }
        if (!s.view.update(d, plugin.getEntityTracker(), 6)) {
            s.features.reset();
            return;
        }
        double step = d.sensitivity.isResolved() ? d.sensitivity.getStep() : Double.NaN;
        boolean full = s.features.add(r.deltaYaw, r.deltaPitch, r.yaw, r.pitch, step, s.view.yaw, s.view.pitch, s.view.distance,
                d.attacksThisTick > 0, d.swingsThisTick > 0, d.ping() / 50);
        if (!full) return;
        double[] f = s.features.compute();
        data.record(d, f);
        GradientBoosting model = data.model();
        if (model == null) return;
        double logit = model.predictLogit(f);
        double score = 1 / (1 + Math.exp(-logit));
        d.lastModelScore = score;
        EvidenceRule rule = "windows".equalsIgnoreCase(getSettings().getString("decision", "evidence")) ? null : data.evidenceRule();
        if (rule != null) {
            if (s.evidenceModel != model) {
                s.evidenceModel = model;
                s.evidence = 0;
            }
            s.evidence = rule.step(s.evidence, logit);
            debug(d, "combat model window " + Math.round(rule.probability(logit) * 100) + "% cheat-like, evidence "
                    + Text.fmt(s.evidence) + " / " + Text.fmt(rule.h));
            if (s.evidence > rule.h) {
                flag(d, 'A', Math.min(3, 1 + (s.evidence - rule.h) / 2), "evidence " + Text.fmt(s.evidence) + " over " + Text.fmt(rule.h)
                        + " (last window " + Math.round(rule.probability(logit) * 100) + "% cheat-like)");
                s.evidence = rule.h * 0.5; // keep watching: another flag needs fresh evidence
            }
            return;
        }
        double override = opt("threshold-override", 0);
        double threshold = override > 0 ? override : model.metaDouble("threshold", 0.95);
        int windows = Math.max(1, Math.min(s.recent.length, optInt("windows", 4)));
        s.recent[s.index] = score >= threshold;
        s.scores[s.index] = score;
        s.index = (s.index + 1) % windows;
        if (s.filled < windows) s.filled++;
        int over = 0;
        double sum = 0;
        for (int i = 0; i < s.filled; i++) {
            if (s.recent[i]) over++;
            sum += s.scores[i];
        }
        debug(d, "combat model score " + Text.fmt3(score) + " (threshold " + Text.fmt3(threshold) + ", " + over + "/" + s.filled + ")");
        if (score >= threshold && over >= Math.max(1, optInt("min-windows", 2))) {
            flag(d, 'A', Math.min(3, 1 + (score - threshold) * 10), "model score " + Math.round(score * 100) + "% (threshold "
                    + Math.round(threshold * 100) + "%), " + over + "/" + s.filled + " windows over, average " + Math.round(sum / s.filled * 100) + "%");
        }
    }
}
