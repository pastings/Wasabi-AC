# Wasabi combat model: training report

_Generated 2026-12-15 17:25 by `build.bat report` (`dev.wasabi.ml.report.TrainingReport`). Every number below is measured on players the model being measured never saw, with thresholds chosen on other players. Re-run it to reproduce._

## Summary

| | Before (v2) | Now (v3) |
|---|---|---|
| Features | 35 | 41 (+ long-horizon click rhythm) |
| Decision | 2 of the last 4 windows over a threshold | calibrated evidence added up over every window (CUSUM) |
| Window AUC (unseen players) | 0.981 | 0.991 |
| Cheaters caught (unseen, 468) | 422 (90.2%) | 441 (94.2%) |
| Legit players flagged (unseen, 504) | 1 | 0 |
| Legit players flagged in 10-minute sessions (fresh, 126) | 2 | 2 |
| Cheaters caught in 10-minute sessions (fresh, 234) | 216 | 227 |
| Cheat families never seen in training, players caught | n/a | 131/156 |

Simulated players: 3 independent seeds × 20 play styles (12 players per cheat, 24 per legit style) × 25 fight windows (2.0 s of combat each), plus a calibration crowd of 20 fresh legit players per style and seed that is never trained on.

## Why

Rule-based checks catch what they were written for. The combat model learns what cheating *looks like* across rotation, aim and clicking at once, so it can flag humanised aimbots and randomised autoclickers that stay under every single check's limit. This run had three goals:

1. **Catch the hard cases.** Autoclickers with human aim and humanised aimbots were the weakest families.
2. **Be honest about generalisation.** Measure on players, seeds and whole cheat families the model never saw.
3. **Get ready for real data.** With the Wasabi network, servers share anonymous labelled fights. The simulation is only the starting point: real fights replace it as they arrive (see *Training on network data*).

## What was trained on

The fight simulator (`FightSimulator`) recreates 1.8.9 combat. A strafing, jumping opponent is rendered one round trip late and interpolated as the client does. Human mouse turns are whole sensitivity steps with reaction time, over/undershoot, flicks and irregular clicking, and each cheat family copies a real rotation or clicking method. **New in this version:** every simulated player gets their own opponent distance, strafe style, jump rate and ping jitter (domain randomisation); many rotation cheats leave pitch alone inside a deadzone, as real modules do; most rotation cheats click with the client's autoclicker, but not all of them; and there are three new families: Bezier-curve rotations, multipoint aim, and drag-clicking legit players (a real source of false positives).

| Profile | Class | Players | Windows |
|---|---|---|---|
| casual player | legit | 72 | 1800 |
| skilled tracker | legit | 72 | 1800 |
| high-sensitivity flicker | legit | 72 | 1800 |
| butterfly / jitter clicker | legit | 72 | 1800 |
| high-ping player | legit | 72 | 1800 |
| low-sensitivity player | legit | 72 | 1800 |
| drag clicker | legit | 72 | 1800 |
| snap KillAura | cheating | 36 | 900 |
| lock KillAura | cheating | 36 | 900 |
| smooth aimbot | cheating | 36 | 900 |
| speed-capped rotations | cheating | 36 | 900 |
| randomiser-table rotations | cheating | 36 | 900 |
| rounded rotations | cheating | 36 | 900 |
| jitter rotations | cheating | 36 | 900 |
| eased rotations | cheating | 36 | 900 |
| bezier-curve rotations | cheating | 36 | 900 |
| multipoint aim | cheating | 36 | 900 |
| humanised aimbot | cheating | 36 | 900 |
| aim assist | cheating | 36 | 900 |
| autoclicker only (human aim) | cheating | 36 | 900 |

## How it was trained

- **Features.** Each window becomes 41 numbers (`CombatFeatures`): rotation speed and acceleration, aim error against the target *as the client saw it* (best render delay searched per window), mouse-grid alignment, repetition and rounding of turns, smoothing ratios, tracking, reaction delay and clicking. **New:** six long-horizon click-rhythm features over the player's last 120 click intervals (spread, kurtosis, skew, lag-1 autocorrelation, entropy, pauses). One 2-second window holds about 20 clicks, too few to tell a randomised autoclicker from a human; 120 are enough.
- **Model.** Gradient-boosted decision trees written from scratch (`GradientBoosting`): 200 trees of depth 3, learning rate 0.1, 80% row subsampling, Newton leaf values with L2, logistic loss with both classes weighted equally.
- **Evaluation.** 5-fold cross-validation grouped by **player**: all windows of a player are in the same fold, so the model is always scored on people it never saw. Thresholds are cross-fitted, too: each fold is judged with thresholds chosen on the other folds' legit players.
- **Decision (new).** Window scores are calibrated with Platt scaling (classes weighted equally, so the result estimates a log-likelihood ratio), capped at ±4.0 per window, and added up with a CUSUM: `S = max(0, S + llr − k)`, k = 1.0. The player is flagged when S passes h, which is the highest S any unseen legit player reached plus a margin of 2.0.
- **Thresholds for long play (new).** Real players fight for hours, and every window is another chance to be flagged. Thresholds are therefore also checked against 200 stitched legit sessions of 600 windows (20 minutes of fighting) and against the calibration crowd, fresh legit players the model never trained on. They cover the rare legit players with unusually clean aim, which is where false positives come from.

## Results

### Separating windows

![ROC curve of v3 vs v2 features](docs/report/roc.svg)

| Seed | AUC v2 | AUC v3 | Windows caught at 1% false windows, v2 | v3 |
|---|---|---|---|---|
| 101 | 0.981 | 0.988 | 88.7% | 92.5% |
| 102 | 0.984 | 0.993 | 88.3% | 92.1% |
| 103 | 0.977 | 0.990 | 87.4% | 92.2% |

![Score histogram for cheating vs legit windows](docs/report/scores.svg)

| Score bin | Cheating windows | Legit windows |
|---|---|---|
| 0.0–0.1 | 2.8% | 88.5% |
| 0.1–0.2 | 1.1% | 6.0% |
| 0.2–0.3 | 1.2% | 2.5% |
| 0.3–0.4 | 1.2% | 1.1% |
| 0.4–0.5 | 0.8% | 0.7% |
| 0.5–0.6 | 0.9% | 0.6% |
| 0.6–0.7 | 1.0% | 0.2% |
| 0.7–0.8 | 1.2% | 0.2% |
| 0.8–0.9 | 2.2% | 0.2% |
| 0.9–1.0 | 87.7% | 0.0% |

A single window is often ambiguous; that is why the decision adds up evidence over many windows instead of trusting one.

### Catching players

![Detection rate per cheat family](docs/report/families.svg)

| Cheat family | Players | v3 + evidence | v3 + 2-of-4 | v2 + 2-of-4 |
|---|---|---|---|---|
| snap KillAura | 36 | 35 | 35 | 36 |
| lock KillAura | 36 | 36 | 36 | 36 |
| smooth aimbot | 36 | 36 | 36 | 36 |
| speed-capped rotations | 36 | 36 | 36 | 36 |
| randomiser-table rotations | 36 | 36 | 36 | 36 |
| rounded rotations | 36 | 36 | 36 | 36 |
| jitter rotations | 36 | 36 | 36 | 36 |
| eased rotations | 36 | 36 | 36 | 36 |
| bezier-curve rotations | 36 | 36 | 36 | 36 |
| multipoint aim | 36 | 36 | 36 | 36 |
| humanised aimbot | 36 | 24 | 24 | 20 |
| aim assist | 36 | 35 | 36 | 35 |
| autoclicker only (human aim) | 36 | 23 | 23 | 7 |

| Legit style | Players | Flagged, v3 + evidence | v3 + 2-of-4 | v2 + 2-of-4 |
|---|---|---|---|---|
| casual player | 72 | 0 | 0 | 0 |
| skilled tracker | 72 | 0 | 0 | 0 |
| high-sensitivity flicker | 72 | 0 | 0 | 0 |
| butterfly / jitter clicker | 72 | 0 | 0 | 1 |
| high-ping player | 72 | 0 | 0 | 0 |
| low-sensitivity player | 72 | 0 | 0 | 0 |
| drag clicker | 72 | 0 | 0 | 0 |

![How fast cheaters are flagged](docs/report/time-to-flag.svg)

| Windows until flagged | Evidence | 2-of-4 rule |
|---|---|---|
| 1 | 0 | 0 |
| 2 | 173 | 373 |
| 3 | 190 | 29 |
| 4 | 47 | 16 |
| 5 | 11 | 7 |
| 6 | 7 | 5 |
| 7 | 3 | 5 |
| 8 | 2 | 0 |
| 9 | 1 | 0 |
| 10+ | 7 | 7 |

### Long sessions

Short evaluations hide a danger: a player who fights for an hour gives the rule hundreds of chances to misfire. Here, 6 fresh players per style and seed (never trained on, never used for thresholds) fight 300 windows each (10 minutes of combat), judged by the shipped thresholds.

| | v2 + 2-of-4 rule | v3 + 2-of-4 rule | v3 + evidence (shipped) |
|---|---|---|---|
| Legit players flagged (of 126) | 2 | 9 | 2 |
| Cheaters caught (of 234) | 216 | 231 | 227 |

This test found the most serious problem of this round. Before the fixes below, 4–10 of 126 fresh legit players (nearly all skilled trackers) were flagged in 10-minute sessions, although none were flagged in the short evaluation. Two causes:

1. **Simulator bug.** Players were seeded with consecutive numbers, and `java.util.Random` gives nearly identical first draws for neighbouring seeds. So the "12 different skilled players" shared almost the same sensitivity, aim gain and reaction time, and the model never saw the variety of real skilled players. Seeds are now mixed (SplitMix64).
2. **Thresholds fitted to short play.** They are now checked against stitched 20-minute sessions and a calibration crowd.

The "before" numbers were measured during development; the table above is regenerated on every run.

### What the model looks at

![Feature importance](docs/report/importance.svg)

| Feature | Importance |
|---|---|
| `pitchless_turns` | 23.3% |
| `yaw_jerk` | 21.3% |
| `click_hist_kurtosis` | 11.5% |
| `reaction_delay` | 9.2% |
| `click_hist_cv` | 5.6% |
| `yaw_accel` | 4.2% |
| `pitch_error` | 3.0% |
| `cps` | 2.8% |
| `click_hist_entropy` | 2.3% |
| `smooth_ratio_cv` | 2.0% |
| `yaw_speed_cv` | 1.8% |
| `yaw_off_grid` | 1.6% |
| `aim_error_sd` | 1.5% |
| `turn_size_pattern` | 1.4% |
| `click_hist_skew` | 0.9% |

## Experiments

Each line was trained and evaluated on the same 3 seeds (468 cheaters, 504 legit players).

| Variant | AUC | Caught, 2-of-4 rule | Legit flagged | Caught, evidence | Legit flagged |
|---|---|---|---|---|---|
| v2 features (35) | 0.981 | 422/468 | 1 | 429/468 | 0 |
| **v3 features (41), shipped** | 0.991 | 442/468 | 0 | 441/468 | 0 |
| v3, each tree sees 60% of features | 0.990 | 442/468 | 0 | 442/468 | 0 |

Evidence-rule settings (drift k, per-window cap). The shipped setting is the one that caught the most with no legit player flagged, chosen on these same simulated players, so its row is slightly optimistic:

| k | cap | Caught | Legit flagged |
|---|---|---|---|
| 1.0 **(shipped)** | 4.0 | 441/468 | 0 |
| 1.0 | 3.0 | 437/468 | 0 |
| 1.5 | 3.0 | 431/468 | 0 |
| 2.0 | 4.0 | 431/468 | 0 |
| 2.5 | 5.0 | 430/468 | 0 |
| 3.0 | 6.0 | 423/468 | 0 |

Model size (seed 101; AUC / cheaters caught with evidence):

| Depth | 100 trees | 200 trees | 400 trees | 
|---|---|---|---|
| 2 | 0.981 / 143 | 0.985 / 144 | 0.987 / 147 | 
| 3 | 0.986 / 147 | 0.988 / 147 | 0.989 / 146 | 
| 4 | 0.987 / 146 | 0.989 / 146 | 0.990 / 139 | 

### Cheats the model has never seen

Each cheat family was removed from training in turn; the model and its thresholds were built without it, then judged on that family's players. This is the best estimate of how Wasabi does against a new cheat client.

![Detection of cheat families never seen in training](docs/report/unseen-families.svg)

| Family left out | Players | Evidence | 2-of-4 rule |
|---|---|---|---|
| snap KillAura | 12 | 11 | 11 |
| lock KillAura | 12 | 12 | 12 |
| smooth aimbot | 12 | 12 | 12 |
| speed-capped rotations | 12 | 12 | 12 |
| randomiser-table rotations | 12 | 12 | 12 |
| rounded rotations | 12 | 12 | 12 |
| jitter rotations | 12 | 11 | 11 |
| eased rotations | 12 | 12 | 12 |
| bezier-curve rotations | 12 | 12 | 12 |
| multipoint aim | 12 | 12 | 12 |
| humanised aimbot | 12 | 4 | 5 |
| aim assist | 12 | 9 | 10 |
| autoclicker only (human aim) | 12 | 0 | 0 |

Total: evidence 131/156, 2-of-4 rule 133/156.

## Successes

- **humanised aimbot**: 20/36 → 24/36 caught.
- **autoclicker only (human aim)**: 7/36 → 23/36 caught.
- No unseen legit player was flagged by the shipped rule (504 players, including drag clickers, butterfly clickers and high-ping players).
- Window AUC rose from 0.981 to 0.991.
- Found and fixed a simulator bug (correlated seeds) that made the simulated population far less varied than intended.

## Failures and open problems

- **humanised aimbot**: only 24/36 caught (66.7%).
- **autoclicker only (human aim)**: only 23/36 caught (63.9%).
- **2 fresh legit player(s) were flagged in 10-minute sessions.** Even one is too many for automatic punishment; CombatModel stays experimental (it alerts, never bans).
- The evidence rule caught fewer cheaters (441) than the 2-of-4 rule (442) on the same scores. It is shipped for safety: legit players flagged 0 vs 0 in short sessions and 2 vs 9 in 10-minute sessions. `decision: windows` brings the old rule back.
- The evidence rule is slower: caught cheaters were flagged after 3.1 windows (6 s of fighting) on average, against 2.5 (5 s) for the 2-of-4 rule. That is the price of not trusting one or two bad windows.
- Click-history features carry over between windows, so consecutive windows are not independent. The evidence rule's sum therefore overstates how sure it is, which is why h is set from legit players' actual peaks (and long stitched sessions) rather than from probability theory.
- **Subtle cheats the model never saw are mostly missed:** humanised aimbot (4/12), autoclicker only (human aim) (0/12). Blatant families are caught even when unseen, because they break human patterns in many ways at once. Subtle ones are caught only once the model has examples, which is the strongest argument for the network: labelled fights from many servers cover cheat clients no simulation has.
- Everything here is **simulated**. The simulator is detailed, but real players are more varied than any simulation, so these numbers are an upper bound. CombatModel stays experimental until enough real labelled fights exist (see the network section).

## Training on network data

Servers running Wasabi share anonymous, labelled fight windows with a collector (`WasabiCollector.jar`). Sharing is on by default, and opting out takes one switch: `ml.network.share: false` or `/wasabi ml share off`. Players with `wasabi.ml.noshare` are never shared. An upload holds only feature numbers, the label and its source, and a per-server pseudonym (HMAC of the UUID with a secret that never leaves the server). It never holds names, UUIDs, IPs, chat, positions or times.

The collector:
- caps every server's share of the training weight, so no single server dominates;
- screens out servers whose labels contradict everyone else's (label noise or poisoning);
- evaluates with folds grouped by **server**, so its numbers say how the model does on a server it has never seen;
- publishes a new model only if it passes the false-positive gate and does not regress on the simulated benchmark;
- signs the model with ECDSA. Plugins load only a model whose signature matches the configured key.

The collector writes its own `report.md` in the same format, with the real-data results, after every training run.

## Reproduce

```
build.bat report        (Windows)
./build.sh report       (Linux / macOS)
```

This retrains everything from scratch with the seeds above. Expect the same numbers: training is deterministic.
