# Wasabi Anticheat

A prediction-based anticheat for **Minecraft 1.8.9** clients on **Spigot 1.8.8** servers. It is written in plain
Java 8 and has no runtime dependencies: no Maven, no ProtocolLib, no shaded libraries.

- [What makes Wasabi different](#what-makes-wasabi-different)
- [Building](#building)
- [Installing](#installing)
- [How it works](#how-it-works)
- [Checks](#checks)
- [Commands](#commands)
- [Permissions](#permissions)
- [Configuration](#configuration)
- [Alerts, punishments and bans](#alerts-punishments-and-bans)
- [Developer API](#developer-api)
- [Testing strategy](#testing-strategy)
- [Known limitations](#known-limitations)
- [License](#license)

---

## What makes Wasabi different

Free anticheats stop at "Player failed Reach (x3)". Wasabi also tries to answer the questions staff ask next.

**Evidence Files.** Every ban (automatic and manual, both configurable) and every `/wasabi evidence <player> [5-30]`
writes one self-contained HTML page to `plugins/Wasabi/evidence/<id>.html`. It contains:
- a 3D replay of the last fight that you can orbit, follow, or watch from the suspect's eyes;
- the suspect's aim ray against every hitbox, trails, and flags popping up at the moment they happened;
- aim error, CPS and reach graphs, and a flag timeline;
- the server facts at the time.

The page needs no plugin or internet connection, so you can share it with appeal staff or attach it to a
ticket. Its SHA-256 is stored, and `/wasabi evidence verify <id | hash>` tells whether a copy was edited. Names can be
anonymised (`evidence.anonymize-players`). The optional read-only web server (`evidence.web`, off by default because
it opens a port) serves `/e/<id>` links with random, unguessable ids.

**Live Fight Inspector.** `/wasabi inspect <player>` vanishes you and draws particles that only you can see:
- the suspect's line of sight (green when it lands on someone);
- the opponent's hitbox as the server has it (green);
- where the suspect's client most likely saw the opponent, given their ping (yellow).

Your action bar shows a live aim-error sparkline, CPS, the reach and angle of the last hit, the learned-model score
and ping. You can watch reach and aim cheats happen instead of guessing from numbers. `/wasabi inspect off` stops it.

**Server-calibrated checks.** Wasabi learns how *this* server's clean players play: reach of hits, hit angle, CPS and
movement-prediction offsets. Only players with no real flag for 10 minutes are counted, and old data fades
slowly. Once enough data exists, flags say things like `reach=3.41 (higher than 99.98% of 41,220 hits on this
server)`. `/wasabi calibrate` shows the population (median, p99, p99.9, p99.99) next to the thresholds and suggests
thresholds that fit the server (Reach tolerance, AutoClicker max CPS, clamped to safe ranges).
`/wasabi calibrate apply` writes the suggestions to config.yml in place (comments kept), and `calibration.auto-apply`
does it by itself.

**Cheat signatures.** The techniques a player's flags reveal are turned into a stable code such as `WSB-7KQ2MD`:
rotation style (aim lock, 2-D smoothing, randomiser tables, ...), aura behaviour (autoblock, keep-sprint, ...),
clicking, movement and packets. The same client with the same settings gives the same code. Codes of banned
players are kept (`fingerprints.yml`). When an online player shows the same signature, or one at least 75% alike,
staff with `wasabi.fingerprint` are told: same setup, possibly the same person on a new account.
`/wasabi fingerprint <player | code>` lists every account seen with it. The signature is also part of Evidence Files.

Honest limits of these features:
- Signatures do **not** name cheat clients. Clients share modules and modes, so a name would be a guess shown as a
  fact. A shared signature is a lead, not proof.
- Calibration needs real traffic (2,000 samples for flag notes, 20,000 for suggestions). On a fresh or tiny server it
  says so instead of inventing numbers.
- The Inspector's yellow box is an estimate from ping, not the client's actual screen.

---

## Building

Requirements: a JDK, version 8 or newer. JDK 9+ is invoked with `--release 8`, so the output always runs on Java 8.

The only compile-time library is `lib/spigot-api-1.8.8-shaded.jar` (the Bukkit/Spigot API, which the server already
provides at runtime). If it is missing, download `spigot-api-1.8.8-R0.1-SNAPSHOT-shaded.jar` from
`https://hub.spigotmc.org/nexus/content/repositories/snapshots/org/spigotmc/spigot-api/1.8.8-R0.1-SNAPSHOT/` and
save it as `lib/spigot-api-1.8.8-shaded.jar`.

```powershell
.\build.bat
```

```sh
./build.sh
```

Both scripts compile `src/main/java`, add `plugin.yml` and `config.yml`, and write **`build/Wasabi.jar`**. Set
`JAVA_HOME` if `javac` is not on your `PATH`. Run `build.bat test` / `./build.sh test` to also run the offline physics
tests (see [Testing strategy](#testing-strategy)).

You can also build by hand:

```sh
javac --release 8 -encoding UTF-8 -cp lib/spigot-api-1.8.8-shaded.jar -d build/classes @sources.txt
jar cf build/Wasabi.jar -C build/classes . -C src/main/resources .
```

> **Package name.** The spec asked for `your.package.wasabi`. `package` is a reserved Java keyword, so that name will
> not compile. The code uses **`dev.wasabi`**.

## Installing

1. Copy `build/Wasabi.jar` into `plugins/`. Do this on a Spigot (or Paper) **1.8.8** server running Java 8 or newer.
2. Start the server. Wasabi writes `plugins/Wasabi/config.yml` and creates `wasabi.db` (SQLite).
3. Wasabi starts in **alerts-only mode** (`general.alerts-only: true`). In this mode it detects, alerts, logs and sets
   back, but it never kicks or bans on its own. Watch the alerts for a few days and tune anything that is noisy on
   your server. Then switch with `/wasabi mode enforcement`.
4. Give your staff `wasabi.alerts` (or `wasabi.admin`).

Notes:

- The packet layer needs the `v1_8_R3` server internals (Spigot or Paper 1.8.8). On any other server version Wasabi
  stays loaded with its event-based checks only, and says so in the console and in `/wasabi status`.
- Reload with `/wasabi reload`, never with `/reload`. A plugin reload re-injects every online player, but any server
  plugin reload is risky.
- If ViaVersion lets newer clients join, those clients use different physics. Their movement is predicted wrong, so
  only use Wasabi when the clients are 1.8.x.

## How it works

```
Netty thread                                       Main thread
------------                                       -----------
packet ─▶ PacketInjector (per-player handler)      WorldTracker: chunk snapshots around players
          │                                        EntityTracker: entity position history
          ▼                                        potion / gamemode / ability sync
      PacketReader (reflection, v1_8_R3)                │
          │                                             ▼ (thread-safe snapshots)
          ▼
      PacketProcessor ─▶ PredictionEngine ─▶ MoveCheck / PacketCheck / AttackCheck
          │                  (1.8.9 physics)              │ Flag
          │                                               ▼
          └────────────── queued to main ─────▶ ViolationManager ─▶ Alerts / Verbose / Logs / Webhooks
                                                          │
                                                          ▼
                                                PunishmentManager (enforcement only) ─▶ kick animation / bans
```

- **Packet layer.** A Netty handler is added to each player's channel by reflection, so ProtocolLib isn't needed.
  Every tick the server sends each player a *transaction* (window 0, negative action number). The reply tells the
  server exactly when the client has received earlier packets. This is how Wasabi measures latency, knows when
  knockback arrived, and knows when block changes reached the client.
- **Prediction engine** (`dev.wasabi.prediction`). Each movement packet is simulated with the 1.8.9 client
  movement code (`moveEntityWithHeading` / `moveEntity`). That includes walking, sprinting, sneaking, jumping,
  sprint-jumping, friction, air acceleration, the 0.005 motion cutoff, step-up, block collisions (slabs, stairs,
  fences, walls, panes, doors, trapdoors, carpets, snow layers, etc.), soul sand, webs, ladders and vines, water,
  lava, depth strider, slime blocks, ice, speed, slowness and jump boost, and item use. The engine tries every
  legitimate input (forward, strafe, jump, sprint, item use) against every possible start motion (normal, each
  pending knockback, attack slowdown). It reports the smallest error, called the *offset*. Checks flag only when no
  legitimate input explains the movement.
- **Uncertainty.** When the engine cannot know what the client saw, the move is marked *uncertain*, and
  prediction-based flags are skipped. Examples: a block changed less than ping + 150 ms ago, chunks are not cached,
  a potion just changed, or position ticks were omitted. Teleports, vehicles, flight, spectator mode, death, join and
  respawn are exempt. When the prediction drifts, the engine re-synchronises to the client.
- **Combat.** Reach, hitbox and through-wall checks use the target's past positions, matched to the attacker's
  latency.
- **Threading.** Packet checks run on the Netty thread, using thread-safe world snapshots. Every Bukkit API call
  (kicks, setbacks, events, inventories) happens on the main thread. The database and webhooks have their own
  threads. A flag raised on the Netty thread is queued to the main thread.

## Checks

All 63 checks can be configured under `checks.<category>.<name>` (see [Configuration](#configuration)).

| Category | Checks |
|---|---|
| Movement | Speed, Fly, NoClip, Jesus, Step, Timer, InvalidMovement, AirMovement, Motion, GroundSpoof, NoSlow, Sprint, VehicleMovement |
| Combat | KillAura, Criticals, Aim *(10 types)*, CombatModel *(learned, experimental until trained)*, AuraBot (hidden test bot), AimLock, AimSmooth, Reach, AutoClicker, Hitbox, MultiAura, AimAssist *(experimental)*, Rotation, Velocity, FastBow, InvalidAttack, ThroughWall |
| World | FastBreak, Nuker, Scaffold, FastPlace, Phase, InvalidBlockInteraction, ImpossibleBlockPlacement |
| Packets | BadPackets, Disabler, PingSpoof, Blink, PacketFlood, InvalidRotation, InvalidPosition, TimerManipulation, CrashExploits, SkinBlinker |
| Inventory | FastClick, InstantEat, InventoryMove, InvalidInventoryActions, ImpossibleEntityInteractions |
| Chat | ChatSpam, MessageFlooding, ExcessiveCommands |
| Automation | AutoBot, AntiAFK, RepetitiveBehavior *(experimental)* |
| World protection | Xray *(statistical, alerts only)*, GameModeAbuse, InvalidWorldInteraction |

What each check looks for is described above its section in `config.yml`, together with its lettered types.

### Aim suite (Aim A-J)

Like the aim checks of AGC-style anticheats: the client turns by whole mouse counts, aims at a target it renders
interpolated and one round trip late, and a human hand is never exact. Each type is one rotation signature of a
family of aimbots / KillAura rotation modes:

| Type | Catches | How |
|---|---|---|
| A SubStep | smoothing without a sensitivity fix, micro jitter | turns smaller than one mouse count of the resolved sensitivity |
| B Linear | fixed rotation speed | the exact same non-zero turn 5 ticks in a row |
| C Proportional | 2-D smoothing, randomised or not | yaw and pitch close the same share of the remaining error, at the best render delay |
| D Pattern | randomiser tables | few distinct turn sizes among the central 80 % of turns, against the sizes the sensitivity allows |
| E Rounded | rotations rounded to 0.1 | most turns are round numbers (sensitivities whose steps land on round values are skipped) |
| F Tracking | aim lock | the aim error stays within 0.6 deg while the target moves 3+ deg per tick, at the best render delay (0 to ping + 4 ticks) |
| G Lock | lock / instant-aim auras | a 25+ deg snap, then two dead-still ticks within 0.5 deg of the target |
| H Wrap | aimbots writing wrapped yaw | a yaw jump of about 360 deg; the vanilla client never wraps yaw |
| I Jitter | rotation randomisation | the turn direction flips on over 70 % of ticks |
| J Easing | eased rotation curves | exactly constant acceleration over 4 ticks |

Aim alerts but never punishes on its own (AutoMod counts its flags). AimAssist (yaw grid), Rotation (pitch grid,
snaps) and AimSmooth stay as they were. **Validation:** `AimTest` simulates fights: humans that move the mouse in
whole counts, react late, overshoot, pause and flick, plus skilled trackers, and one aimbot per type. Each aimbot is
caught 20/20 within a minute, and 0 of 400 simulated humans are flagged in the test (0 of 2,500 more in a one-off
run with unseen seeds). These are simulated players: the thresholds still need checking with verbose on real
players. Known limits: a cheat that turns in whole mouse counts, adds human-like noise and delay and avoids all ten
signatures is not caught here. That is what CombatModel is for.

### Learned combat model (CombatModel)

Watchdog does not hand-tune its combat detection: it trains models on labelled fights. Wasabi does the same in
pure Java with no libraries: gradient boosted trees trained on simulated fights out of the box, then on labelled
fights from this server and, through the **Wasabi network**, from every server that shares.

**[report.md](report.md) is the full training report**: what was trained, how, why, every experiment, successes,
failures and charts. It is regenerated from scratch with `build.bat report` (deterministic, about 3 minutes).

1. **Features.** During fights (an attack in the last 800 ms, target within 6 blocks), every 40 combat ticks become
   one window of 41 statistics:
   - Rotation: speed and its variation, acceleration and jerk relative to speed, pitchless turns, snaps, direction
     flips and yaw/pitch correlation.
   - Aim error and clicking: aim error after each tick and at each hit, the share of the remaining error closed per
     tick, CPS, click-interval spread and kurtosis, hit ratio and distance.
   - The Aim suite's signatures: off-grid and sub-step turns, linear runs, constant acceleration, rounded turns,
     turn-size patterns, tracking spread, 2-D proportional turns, reaction delay beyond ping, how turns follow the
     target, and the target's angular speed.
   - **Click rhythm over the last 120 clicks** (spread, kurtosis, skew, lag-1 autocorrelation, entropy, pauses).
     One window holds about 20 clicks, too few to tell a randomised autoclicker from a human; 120 are enough.

   The target is taken as the client renders it (interpolated a third of the way per tick), and aim errors at the
   render delay that explains the player best (0 to ping + 4 ticks). Windows go to
   `plugins/Wasabi/ml/samples-<date>.csv` with only the player's UUID and the time (`ml.retention-days`, 30 by
   default). Players who bypass checks, operators included by default, are not recorded.
2. **Simulated fights.** `FightSimulator` produces 1.8.9 fights for 7 legit play styles (casual, skilled tracker,
   high-sensitivity flicker, butterfly clicker, drag clicker, high ping, low sensitivity) and 13 cheat families
   (snap and lock KillAura, smooth, speed-capped, eased, jitter, randomiser-table, rounded and Bezier-curve
   rotations, multipoint aim, humanised aimbot, aim assist, autoclicker). Every simulated player gets their own
   opponent behaviour and ping jitter, and many cheats leave pitch alone inside a deadzone, as real modules do. On
   first start without a model (`ml.starter-model`), a starter model is trained on these fights in the background.
3. **Labelling.** `/wasabi ml label <player> <cheat|legit> [hours-back] [hours-ahead]` marks a period of a player's
   fights. For example, `/wasabi ml label Steve legit 0 2` labels the next two hours of a lab session. Bans issued by
   Wasabi's checks and AutoMod label the 24 hours before the ban as cheating (`ml.auto-label`). Players with
   `wasabi.ml.legit` are recorded as legit.
4. **Training.** `/wasabi ml train` trains on the real labelled fights plus the simulated ones (twice as many legit
   players as cheaters per style). It is evaluated **on players it never saw** (5-fold cross-validation grouped by
   player), and its thresholds are always chosen on other players. They must also hold over stitched 20-minute legit
   sessions and over a crowd of fresh simulated legit players who are never trained on. Those players cover the rare
   legit players with unusually clean aim, where false positives come from.
5. **Deciding (evidence).** Each window's score is calibrated (Platt scaling) into a log-likelihood ratio, capped,
   and added up with a CUSUM: `S = max(0, S + llr - 1)`. The check flags when S passes the level chosen in training,
   so steady moderate evidence counts and single spikes do not. `decision: windows` brings back the old rule
   (2 of the last 4 windows over a threshold). The check ships **experimental** (alerts and verbose only, never
   punishes).

**Results on simulated players the model never saw** (from report.md, 3 seeds):

| | Before (v2) | Now |
|---|---|---|
| Cheaters caught (468) | 422 | 441 |
| Legit players flagged (504) | 1 | 0 |
| Legit players flagged in 10-minute sessions (126 fresh players) | 2 | 2 (the old rule on the new features: 9) |
| Randomised autoclicker with human aim | 7 / 36 | 23 / 36 |
| Cheat families left out of training entirely | | 131 / 156 (subtle families mostly missed) |

The honest parts:
- Everything above is simulated; real players are more varied. That is why the check stays experimental and why
  the network exists.
- **Long play is where false positives hide.** The short evaluation showed 0 legit players flagged, but 10-minute
  sessions flagged some. Tracking this down found a simulator bug: neighbouring seeds made near-identical "different"
  players. It is fixed, and thresholds are now checked against long sessions. 2 of 126 fresh legit players are
  still flagged in 10-minute sessions, so even one alert from this check is a lead, not proof.
- The evidence rule is about as good as the old rule at catching cheaters (441 vs 442) and safer over long sessions
  (2 vs 9 legit flagged). It is slightly slower: about 6 s of fighting instead of 5.
- Subtle cheats the model has never seen are mostly missed (humanised aimbot 4/12, autoclicker 0/12 when left out of
  training). Blatant ones are caught even when unseen.

### Wasabi network (opt-out data sharing)

Every server labels a few cheaters; together they label thousands. Servers running Wasabi share **anonymous,
labelled fight windows** with a collector, which trains one model on all of them and publishes it **signed**. Each
server downloads it and uses it until it has a model trained on enough of its own labelled fights
(`ml.network.use-model: auto`).

**Opting out** (server owners, admins, staff):
- `ml.network.share: false` in config.yml, or `/wasabi ml share off` (permission `wasabi.ml.share`): nothing is ever
  sent. `/wasabi ml share on` opts back in, and `/wasabi ml share` shows the status and exactly what is shared.
- `wasabi.ml.noshare` on a player or group (staff, for example): their fights are never shared, even when the server shares.
- `ml.network.download-model: false` stops downloading the network model.

**What is sent**, per labelled window and nothing else: the 41 feature numbers, the label, where the label came
from (auto-ban, staff ban, staff label, `wasabi.ml.legit`), and a pseudonym (HMAC-SHA256 of the UUID with a secret
that never leaves `ml/network.yml`, so the collector can group a player's windows but cannot tell who it is or link
them across servers). Uploads also carry a random install id and the Wasabi version. **Never sent:** names, UUIDs,
IP addresses, chat, positions, worlds, times, or unlabelled fights. Windows are shared only once they are 26 hours
old, when a ban's label is final. Uploads use HTTPS only (plain HTTP only to localhost), and the console says what
is shared on every start.

**Trust.** Models are signed with ECDSA P-256. A server only loads a network model whose signature matches the
configured public key and whose feature set matches its own, and the model file format is validated before use, so
a tampered or malicious file is refused. The collector guards the shared model:
- No server may carry more than 20% of the training weight.
- A server whose labels contradict everyone else's is screened out. This guards against careless labelling and
  deliberate poisoning.
- Evaluation holds out whole **servers**.
- A model is published only if it passes the false-positive gate and does not regress on a simulated benchmark.
- Every run writes its own `report.md`.

**Running the collector** (project maintainers or private networks; `build/WasabiCollector.jar`, pure Java):

```
java -jar WasabiCollector.jar keygen collector     create the signing key, print the public key
java -jar WasabiCollector.jar serve  collector     run it (settings in collector/collector.properties)
java -jar WasabiCollector.jar train  collector     train once now and write collector/report.md
```

Put it behind an HTTPS reverse proxy, then set the address and public key in `NetworkClient.DEFAULT_ENDPOINT` /
`DEFAULT_PUBLIC_KEY` for a release, or per server in `ml.network.endpoint` / `ml.network.public-key`. **This
repository ships with both empty**: until a collector is deployed and configured, nothing is shared or downloaded,
and the console says so.

### Lettered types (KillAura (A), Speed (B), ...)

Most checks hold several **types**. Each type catches a different way of cheating, or a different way of bypassing
the other types, and alerts name the one that fired: `Daffily failed KillAura (G) [x4]`. Hovering an alert shows the
type's name and what it means, and `/wasabi checks <check>` lists every type with its state. Types share their check's
VL, thresholds and punishments. Switch single types off with `options.disabled-types: [B]`.

The types were derived from reading the movement, combat and packet modules of about 110 public 1.8.9 cheat clients
(the `xDd01/Minecraft-Cheat-Source-Codes` and `chocopie69/Minecraft-Modifications-Sources` collections). Their modes
were grouped into families by *what they send*, and each family that Wasabi did not already catch got a type based on
a rule the vanilla 1.8.9 client cannot break. No cheat code is included in Wasabi.

| Check | Types |
|---|---|
| KillAura | A NoSwing, B Post, C KeepSprint, D Snap-back, E Switch, **F AutoBlock** (hits while a block or bow draw is up), **G Unblock** (release, hit and re-block in one tick) |
| Criticals *(new)* | **A Packet** (`+0.0625` / `+1e-6` / NCP offsets back to the take-off height in the air), **B MiniJump** (hits in hops lower than a jump) |
| NoSlow *(new)* | **A Packet** (release / re-block around every movement packet: NCP, Hypixel, AAC modes), **B Speed** (moving faster than the item-use slow-down allows) |
| Disabler *(new)* | **A Abilities**, **B Steer**, **C Spectate**, **D Transaction** (forged `accepted=false` replies), **E Placement** (void / invalid-face placements) |
| Velocity | A Horizontal, **B Vertical** |
| GroundSpoof | A Ground (NoFall), **B Air** (NoGround: walking on the ground claiming air) |
| Scaffold | A Ray, **B Cursor** (click position not on the clicked face), **C HitPoint** (click position not where the look ray hits) |
| Sprint | A Start, B Sneak, C Hunger, **D Reset** (two sprint toggles in one tick: W-tap / SuperKnockback) |
| BadPackets | A Position, B Slot, C SlotRepeat, D Action, E Rotation, F Command, G Settings, **H Order** (packets after the sprint/sneak update, which the 1.8 client always sends last) |
| Speed | A Prediction, B Omitted, C Ceiling |
| Fly | A Prediction, B Hover |
| Step | A Prediction, B Ceiling |
| Jesus | A Solid, B Speed |
| AutoClicker | A CPS, B Randomised, C Consistency |
| Rotation | A Snap, B GCD |
| ChestStealer | A Reaction, B Rhythm |
| PingSpoof | A Order, B KeepAlive, C Desync, D Withheld |

The packet-order types (KillAura F/G, NoSlow A, Sprint D, BadPackets H) rely on the 1.8.9 client's tick order:
input (attacks, swings, item use and release, slot changes, clicks) first, then at most one sprint and one sneak
update, then the movement packet. Players joining through **ViaVersion** with a 1.9+ client follow a different order
and are skipped by those types (Wasabi reads the client version from ViaVersion when it is installed).

Elytra checks are deliberately not
included, because 1.8 has no elytra. Elytra checks are deliberately not
included, because 1.8 has no elytra.

Every check runs in one of four modes:

- **normal**: detect, alert, mitigate (setback or cancel), and punish in enforcement mode.
- **silent** (`silent: true`, or `/wasabi checks <check> silent`): detect, log and alert with a `[SILENT]` tag. It
  never mitigates or punishes. Useful for watching cheaters without them noticing.
- **experimental** (`experimental: true`): flags go to verbose only, and to alerts if `alerts.alert-experimental` is
  set. Experimental checks never punish.
- **disabled** (`enabled: false`).

Exploit protections act no matter which mode a check is in. NaN or out-of-world positions, oversized NBT and
books, oversized payloads and packet floods above the hard limit are always dropped or disconnected, because
letting them through would put the server at risk.

### Inspired by the big ones

- **Punishments always come from Wasabi.** Ban and kick screens, warnings, staff notices, history, the GUI and
  Discord webhooks show "Wasabi" as the issuer (`ban-message.staff`), never the staff member. The real issuer is
  only written to the server's own `logs/` files, for the owner.
- **Detection types in alerts.** Checks with several detections say which one fired, like AGC and Vulcan:
  `Daffily failed KillAura (Snap-back) [x6]`. Alert, verbose and hover formats have the `%type%` placeholder.
- **More 1.8.9 cheat checks:**
  - **Sprint:** starting or keeping a sprint with 6 or less food, while blind, sneaking or using an item. The
    1.8.9 client cannot do any of these, but "omni / hunger / keep" sprint modules do. Sprinting sideways or
    backwards was already caught by the movement prediction.
  - **Blink:** the client keeps answering transactions, which proves it is running, but sends no movement for
    over a second (blink, fake lag).
  - **AutoHeal:** switching slots after using a soup or potion in the same client tick. A keyboard cannot do this,
    because the client handles every slot change before the use (AutoSoup, AutoPot).
  - **FastBow:** a bow drawn or food eaten with a burst of movement packets. The 1.8 server advances item use per
    packet, so these cheats send extra packets. Bursts right after a connection stall are ignored.
  - **ChestStealer:** the first click in a container lands faster than human reaction (ping removed), or items are
    shift-clicked out at an exact tick rhythm.
  - **KillAura, now also:**
    - *Snap-back:* the sent rotation turns onto the target for the attack and straight back the next tick (silent
      rotations).
    - *Switch:* two targets more than 90 degrees apart hit within one tick.

- **Transaction-confirmed lag compensation (Polar / Grim style).** Each server tick Wasabi records where every
  nearby entity is and sends each player a transaction right after that tick's movement packets. A reply proves the
  client had received those positions.
  - When a player attacks, reach, hitbox, through-wall and aim checks use exactly the positions the client had
    confirmed, plus 3 ticks of client-side interpolation.
  - This replaces "everything within ping + 200 ms": the window no longer grows with ping, so faking ping or
    lag-switching gives no extra reach.
  - The ping window is only a fallback until the first reply (`detection.transaction-compensation`,
    `interpolation-ms`).
  - Transaction ids are handed out on the connection thread, so they reach the client in order. A reply that skips
    or reorders one is flagged by PingSpoof: a real client answers strictly in order, while blink, fake-lag and
    "disabler" modules do not.
- **AimSmooth.** Modern auras turn a fixed share of the remaining angle to the target each tick. Wasabi measures
  that share over 40 combat ticks and flags when it barely varies; human aim varies wildly.
- **Randomised autoclickers.** Delays drawn evenly from a range give a flat distribution with no pauses, which
  AutoClicker now flags. In the offline test it caught 98% of randomised samples and flagged 0% of human-like ones.
- **Position spam.** The 1.8 client only sends its position after moving more than 0.03 blocks or every 20th tick.
  A position packet that breaks that rule comes from packet-multiplying modules (BadPackets).

- **Flag limit.** Anyone who collects 150 flags within an hour is banned for 1 day, whatever the per-check VLs say
  (`punishments.flag-limit`). Experimental, silent and lag-affected flags do not count, and the count survives
  relogs. It also applies in alerts-only mode unless `ignore-alerts-only` is turned off. `/wasabi status <player>`
  shows the count as a meter.
- **AuraBot (bot test, AntiHaxerMan style).** When a combat check flags (or staff run `/wasabi bot <player>`), a
  fake player that only the suspect's client knows about circles behind them for 5 seconds. Legit players cannot hit
  it, because it stays outside their view. KillAuras that attack everything in range do. Hits are judged against
  the lag-compensated positions the client could have been seeing, and the server never sees them. Auras that skip
  tab-less or invisible players, or that only fight back, will not take the bait, so a clean test proves nothing.
- **AimLock.** Hits that land within about a degree of the hitbox centre, again and again, while the attacker turns
  quickly. Human aim scatters; lock-on aimbots do not. Alerts only by default.
- **Combat mitigation (Polar style).** After a combat flag, the player quietly loses a share of their hits (up to
  60 %) and the rest deal less damage, for 20 seconds (`mitigation.combat`). Their opponents are protected while
  evidence builds up, and a false positive costs a legit player only a few hits.
- **Ban waves (Watchdog style).** With `punishments.ban-wave.enabled`, automatic bans are queued and executed
  together every 30 minutes, so cheat developers cannot tell what got them caught. Queued players stay fully
  mitigated. `/wasabi banwave` shows the queue, removes players and runs the wave early. `/wasabi stats` shows
  flags, bans, mitigation and bot-test numbers.
- **Client brand (Vulcan style).** Staff see which client every player joined with (`alerts.client-brand`).

## Commands

`/wasabi` (aliases `/wac`, `/anticheat`). Running it without arguments shows a paginated, clickable help page with
only the sub-commands you are allowed to use (hover for details, click to type the command).

### Look and feel

Everything follows the alert format's palette: dark grey brackets, bold dark green `Wasabi`, white text and dark
green highlights. One-line replies start with the spec prefix `[ Wasabi ] »`. Multi-line output is a **panel**: a
green corner opens it with the brand and title, a green rail runs down the left edge (`│ Mode » Alerts only`), and a
corner with a fading rule closes it. Violation levels are shown as **heat meters** (`[||||||||····]`) whose segments
turn yellow at the alert threshold and red at the escalated one, so the bar itself shows how close a player is to
each threshold. Alert hovers are mini panels too. Every glyph is in Minecraft 1.8's default font, so nothing falls
back to the blurry unicode font. The whole palette (and the rail, arrow, bullet and meter colours) is configurable in
the `theme` section.

**Staff HUD.** Staff with alerts on get a live detection ticker above the hotbar:
`Wasabi » Daffily » Speed [|||||||·····] 14 VL  +2`: the most recently flagged player, the check, a heat meter,
and how many other players were flagged in the last few seconds. It disappears 3 s after the last flag, pauses
during replays, and each staff member can turn it off with `/wasabi hud` (`alerts.hud.*`).

| Command | Description | Permission |
|---|---|---|
| `/wasabi alerts [on\|off]` | Toggle alerts | `wasabi.alerts` |
| `/wasabi hud` | Toggle the live detection ticker in your action bar | `wasabi.alerts` |
| `/wasabi verbose` | Toggle verbose (every flag, full details) | `wasabi.verbose` |
| `/wasabi notify <message>` | Message all online staff | `wasabi.alerts` |
| `/wasabi status [player]` | Plugin status (TPS, mode, storage, packet layer) or player status | `wasabi.command.status` |
| `/wasabi ping <player>` | Transaction RTT, keep-alive ping, jitter | `wasabi.command.status` |
| `/wasabi violations <player>` | Violation levels per check with VL bars (click one to clear it) | `wasabi.command.status` |
| `/wasabi flags <player>` | Recent stored flags | `wasabi.command.status` |
| `/wasabi history <player>` | Ban and punishment history | `wasabi.command.status` |
| `/wasabi spec <player\|off>` | Spectate a player (restores your location and game mode) | `wasabi.command.spec` |
| `/wasabi replay <player> [seconds] [speed] [pov] [force]` | Replay a player's last fight (1-30 s) as ghosts only you can see; refuses without flags unless `force` | `wasabi.command.replay` |
| `/wasabi replay pause\|next\|back [s]\|speed <x>\|pov\|restart\|stop\|controls` | Control the replay you are watching (also clickable in chat) | `wasabi.command.replay` |
| `/wasabi bot <player>` | KillAura bot test; the result is sent to you when it ends | `wasabi.command.bot` |
| `/wasabi banwave [run\|remove <player>]` | Show the ban-wave queue, run it now, or remove a player | `wasabi.command.ban` |
| `/report <player> [reason]` | Report a player (reason menu without a reason) | `wasabi.report` (everyone) |
| `/reports [all]`, `/wasabi reports` | Open reports, clickable | `wasabi.reports` |
| `/wasabi report <info\|claim\|accept\|deny> <id>` | Handle a report | `wasabi.reports` |
| `/wasabi tp <player>` | Teleport to a player, vanishing first | `wasabi.command.tp` |
| `/wasabi hub` | Staff hub: suspects by suspicion, reports, your settings | `wasabi.command.gui` |
| `/wasabi chat <all\|escalated\|none>` | How many alerts reach your chat | `wasabi.alerts` |
| `/wasabi score [player]` | AutoMod suspicion scores | `wasabi.command.status` |
| `/wasabi stats` | Flags since enable, most-flagged checks, bans in 24 h / 7 days, mitigated players, bot tests | `wasabi.command.status` |
| `/wasabi checks` | All checks by category, coloured by state (hover for details) | `wasabi.command.status` |
| `/wasabi checks <player>` | The player's active checks, their VLs, and which checks the player bypasses | `wasabi.command.status` |
| `/wasabi checks <check>` | Details of one check, with enable/silence buttons for admins | `wasabi.command.status` |
| `/wasabi checks <check> <on\|off\|silent\|unsilent>` | Toggle a check (saved to config.yml) | `wasabi.admin` |
| `/wasabi clear <player> [check]` | Clear violation levels | `wasabi.command.clear` |
| `/wasabi kick <player> [reason]` | Kick with the kick animation | `wasabi.command.kick` |
| `/wasabi ban <player> [duration] [reason]` | Ban; duration like `30m`, `12h`, `7d`, `2w`, `perm` | `wasabi.command.ban` |
| `/wasabi unban <player>` | Lift the active ban | `wasabi.command.unban` |
| `/wasabi bans` | Active bans (click one to unban) | `wasabi.command.unban` |
| `/wasabi freeze <player>`, `/freeze <player>` | Freeze for inspection | `wasabi.command.freeze` |
| `/wasabi thaw <player>`, `/thaw <player>` | Unfreeze | `wasabi.command.thaw` |
| `/wasabi warn <player> <message>` | Warn (chat and title) | `wasabi.command.warn` |
| `/wasabi gui [player]` | Staff GUI (see below) | `wasabi.command.gui` |
| `/wasabi mode [alerts\|enforcement]` | Show or switch the operating mode | `wasabi.admin` |
| `/wasabi profile <list\|save\|load> [name]` | Save or load whole configuration profiles (`plugins/Wasabi/profiles/`) | `wasabi.admin` |
| `/wasabi dump <player>` | Write recent flags and movement to `logs/evidence/` | `wasabi.admin` |
| `/wasabi reload` | Validate and reload `config.yml` | `wasabi.admin` |

### Reports (Hypixel / Minemen style)

- **`/report <player>`** opens a menu of reasons (KillAura, Reach, AutoClicker, Anti-Knockback, Fly, Speed,
  Scaffold, X-Ray, Other cheats, Chat abuse; editable in `reports.reasons`). `/report <player> <reason>` skips the
  menu. Everyone may report (`wasabi.report`). There is a 60 s cooldown and one report per player pair every 10
  minutes. You cannot report yourself, and vanished staff cannot be reported (they look offline).
- **Stacking.** Reports on the same player within 10 minutes stack into one report (`#12 (x3)`).
- **Staff notification.** Every online holder of `wasabi.reports` gets **one line** with a sound, so chat stays
  readable on busy servers: `REPORT #12 Daffily x3 · KillAura · 7 flags [Open] [Spec] [Replay]`. Hovering it shows
  the details, and **[Open]** opens the report menu (`reports.notification: FULL` prints the whole panel instead).
  The report menu has:
  - who was reported (ping and VL), the reason, and who reported them
  - **Wasabi's verdict**: "SUPPORTED: 7 matching flags (KillAura x5, Hitbox x2)" or "no matching flags in the last
    5 min"
  - buttons: **Teleport** (vanished), **Spectate**, **Replay**, **Flags**, **Panel**, **Bot test**,
    **Violations**, **Claim**, **Accept**, **Deny**
- **`/reports`** opens the report queue as a menu: one head per report with the reason, reporters, age, claim
  status, Wasabi's evidence and the suspicion score. Left-click opens it; right-click claims it. `/reports all` lists
  closed ones in chat. Staff are
  reminded of open reports when they join.
- **Feedback for reporters.** When a report is accepted, or the reported player is banned by anyone, every reporter
  gets "Thank you! Action was taken on a player you reported." The message never names the player. Reporters who
  are offline get it when they next join.
- Reports are stored in `plugins/Wasabi/reports.yml` and can be sent to the Discord webhook (`webhooks.events.reports`).

### Staff hub, quiet chat and AutoMod

- **`/wasabi hub`** (also the compass in staff mode) is one menu for everything:
  - your chat level, alerts and HUD toggles
  - the report queue
  - staff mode
  - every player who flagged, ranked by suspicion. Each head shows the meter, total VL, ping, their top checks
    from the last 5 minutes, and whether they are mitigated or in a bot test. Left-click opens the player panel,
    right-click spectates, shift-click shows their flag log.
- **Flag log menu.** Every flag with time, VL, ping, TPS and details, plus buttons to watch the replay or open the
  panel.
- **Chat levels.** Each staff member picks how much reaches their chat with `/wasabi chat <all|escalated|none>` or
  the hub. ESCALATED (the default, `alerts.chat-default`) only puts serious alerts in chat; everything else runs on
  the action-bar HUD ticker. The choice is saved in `staff-preferences.yml`.
- **AutoMod** replaces the separate per-check punishment ladders with **one suspicion score per player (0-100%)**:
  - **How the score is built:**
    - Every check's VL counts relative to its escalated threshold, weighted by category (combat 35, movement 30,
      packets 25...).
    - Flags in several categories at once multiply it.
    - Getting caught by the AuraBot test adds 40.
    - The score falls as violation levels decay.
  - **Staged actions** (`automod.actions`): 35% mitigate combat, 55% start a bot test, 75% kick, 92% ban for 7 days.
    Each fires once and re-arms after the score falls well below it. There are also `command` actions for your
    own punishments.
  - **Ban safety:** an automatic ban needs at least 2 different checks (or an AuraBot catch), enough TPS and a sane
    ping; otherwise it becomes a kick.
  - **Alerts-only mode:** while `alerts-only` is on, AutoMod only says what it would have done.
  - **Where to see it:** `/wasabi score [player]`, the hub and the player panel. The 150-flag one-day ban still
    applies on top. Set `automod.replace-check-ladders: false` to keep the old per-check ladders as well.

### Staff mode and vanish

- **`/vanish [player]`** (or `/wasabi vanish`): you disappear from the world and the tab list for everyone without
  `wasabi.vanish.see`. They get a fake vanilla "left the game" message, so it looks as if you logged off.
  Reappearing sends a fake "joined the game". While vanished you cannot pick up items, mobs ignore you, you take no
  damage, do not get hungry, cannot trigger pressure plates and cannot hurt anyone. Vanish survives relogs (your
  join and quit messages are hidden) until a restart. The action bar shows VANISHED while the staff HUD is quiet.
- **`/staff`** (or `/wasabi staff`): your inventory, armour, game mode, location, flight, health, hunger, XP and
  effects are saved, also to `plugins/Wasabi/staffmode/`, so a crash cannot lose them. You are vanished and can fly,
  and your hotbar becomes a tool belt. Right-click with:
  - **Teleporter**: jump to the block you look at.
  - **Inspect**: open the panel of the player you click.
  - **Freeze**: freeze or thaw the player you click.
  - **Random player**: teleport to a random player.
  - **Top suspect**: teleport to the player with the highest VL.
  - **Players**: open the player list.
  - **Vanish**: toggle vanish.
  - **Leave**: restore everything.

  Tools cannot be dropped or moved, and building is off (`staff-mode.allow-building`).
- **Spectate and replay use vanish.** `/wasabi spec` and replays vanish you and let you fly in your own game mode
  instead of switching to spectator mode (`staff.spectate-mode: SPECTATOR` brings the old behaviour back).
- **Operators bypass checks** automatically (`bypass.operators.enabled`; `bypass.operators.except` lists checks that
  still apply to them). An operator can turn their own bypass off with `/wasabi bypass`, for example to test a
  hacked client, until the server restarts.

### Staff GUI

- **Players**: every online player, sorted by violation level, with ping, a VL bar, their top check and their
  status (frozen players glow). Paginated. The bottom bar opens the checks menu, the bans list, and shows server info.
- **Player panel**: player info (client, sensitivity, trust, playtime), ping, total violations (shift-click to clear
  all), active / bypassed / disabled check counts, punishment status (frozen, being kicked, server mode), one item
  per flagged check (click: that check's recent flags with details; shift-click: clear it), and the punishment row:
  Freeze / Thaw, Warn, Kick, Ban (reason picker + duration picker), Spectate, Replay, Evidence dump.
- **Bans**: all active bans with reason, staff, date and remaining time; shift-click to unban. Opening the panel of
  an offline banned player shows the ban and an Unban button.
- **Checks**: all checks by category; left-click toggles enabled, right-click toggles silent.

Destructive GUI actions (ban, unban, clear all) need a shift-click.

All commands check permissions, validate their arguments, tab-complete, and record staff actions to
`logs/staff.log`, the database, and (if enabled) a webhook. Offline players are resolved from Wasabi's own records
first, then from the server's player data.

## Permissions

| Node | Default | Meaning |
|---|---|---|
| `wasabi.admin` | op | Everything below *except* bypass |
| `wasabi.alerts` | op | Receive alerts and staff notifications |
| `wasabi.verbose` | op | Use verbose |
| `wasabi.command` | op | `/wasabi` help |
| `wasabi.command.kick` / `ban` / `ban.permanent` / `unban` / `freeze` / `thaw` / `warn` / `spec` / `replay` / `bot` / `status` / `clear` / `gui` | op | Individual commands |
| `wasabi.bypass` | **false** | Bypass every check. Operators bypass anyway through `bypass.operators` (configurable) |
| `wasabi.vanish` / `wasabi.vanish.others` / `wasabi.vanish.see` / `wasabi.staffmode` | op | Vanish yourself / others, see vanished players, staff mode |
| `wasabi.bypass.<check>` | **false** | Bypass one check, e.g. `wasabi.bypass.speed` |
| `wasabi.bypass.animation` | **false** | Kicked immediately, with no kick animation |
| `wasabi.silent.<check>` | op | Toggle a check's silent mode |
| `wasabi.evidence` | op | `/wasabi evidence`, and ban notices with the Evidence File link |
| `wasabi.inspect` | op | `/wasabi inspect` (Live Fight Inspector) |
| `wasabi.calibrate` | op | `/wasabi calibrate` |
| `wasabi.fingerprint` | op | `/wasabi fingerprint`, and notices when a signature matches a banned player's |
| `wasabi.ml.share` | op | `/wasabi ml share on/off` (opt the server in or out of the Wasabi network) |
| `wasabi.ml.noshare` | **false** | This player's fights are never shared with the Wasabi network |
| `wasabi.broadcast` | true | See the public ban broadcast when `broadcast.require-permission` is on |

## Configuration

`plugins/Wasabi/config.yml` is fully commented. Its sections are General, Theme, Detection, Movement, Violations and Trust,
Alerts, Verbose, Punishments, Kick animation, Ban system, Ban message, Public broadcast, Freeze, Warn, GUI, Storage,
Logging, Webhooks, Performance, Messages, and Checks.

Every check has the same keys:

```yaml
checks:
  movement:
    speed:
      enabled: true
      experimental: false
      silent: false
      mitigation: true            # set back / cancel when flagging
      vl-per-flag: 1.0
      decay:
        interval-seconds: 15      # every 15 s without a flag ...
        amount: 1.0               # ... VL drops by 1
      alert-threshold: 12
      escalated-threshold: 20
      max-vl: 200
      punishments:                # enforcement mode only
        - "30:kick"
        - "40:ban"                # "40:ban:7d" for a temporary ban, "25:command:<console command> %player%"
      options:                    # check-specific tuning
        threshold: 0.03
```

**Validation and reload.** `/wasabi reload` parses the file before applying anything. It range-checks the values,
reports each problem (in chat, the console and `logs/config.log`), and uses a safe default for every invalid value.
If the file does not parse on `/wasabi reload`, the previous configuration stays active. If it does not parse at
startup, the built-in defaults are used, and alerts-only mode is the default.

**Storage.** `storage.type: sqlite` (the default) uses the SQLite driver that ships with Spigot. If SQLite cannot
start, Wasabi falls back to YAML files and says so. All database access runs on one background thread. Stored data:
bans (with history), the punishment and staff-action log, frozen players, flags (`storage.store-flags`), player
profiles (trust, play time), and violation levels across reconnects (`storage.persist-violations`). Plain-text logs
are written to `plugins/Wasabi/logs/` (`flags.log`, `punishments.log`, `staff.log`, `errors.log`, `config.log`) and
rotated at `logging.max-file-size-mb`.

**Webhooks.** Discord webhooks are off by default. When on, they post bans, unbans and kicks. Flags (from a minimum
VL, with a cooldown), staff actions and errors can be turned on separately. Messages are sent from a background queue
that is rate-limited and honours Discord's 429 responses. No UUIDs or coordinates are sent unless
`webhooks.include-uuid` / `include-coordinates` are enabled, and mentions are disabled.

## Alerts, punishments and bans

- **Alerts go to staff only.** Ordinary players never see them. The format is
  `&8&l[ &2&lWasabi &8&l] &l&r» &2<player> &rflagged &2<cheat> &r&l(x<VL>)`. Alerts start at a check's
  `alert-threshold` (12 by default); `escalated-threshold` (20) uses the same format (configurable separately) and
  plays a sound to staff the first time it is crossed. Alerts for the same player and check are grouped: at most one
  line every `alerts.cooldown-ms` (2.5 s), and the hover says how many flags were grouped into it. Hovering shows
  the check, VL, ping, TPS, client brand, location and details; clicking opens the player panel. Flags raised during
  lag carry a `[LAG]` tag. Verbose is one short line per flag, like
  `[Wasabi] Player flagged Speed (VL: 14) | Ping: 52ms | TPS: 20.0 | X: 120.5 Y: 65 Z: -42.0`, with the details in
  the hover.
- **The violation level** goes up by `vl-per-flag` and decays over time. One check can add at most
  `violations.max-vl-per-second` (6) per second, so a burst of flags cannot jump straight to the punishments. Wasabi keeps recent flags per player for
  the GUI and evidence dumps. The optional trust system (off by default) can lower the VL gained by long-standing
  clean players by at most `trust.max-reduction`. It never makes anyone immune, and exploit checks are never
  reduced.
- **Punishment ladder** (enforcement mode only). Each rung runs once when its VL is reached. A rung is skipped,
  and staff are told why, when any of these is true:
  - TPS is below `detection.min-tps-for-punishment`
  - the server just had a lag spike
  - the player's ping or jitter is too high
  - the flag was not reliable
  - the check is silent or experimental
  - a `WasabiPunishEvent` was cancelled

  Automatic bans are off by default (`punishments.automatic-bans: false`, so a ban rung kicks instead). Even when
  they are enabled, a ban also needs at least `punishments.min-flags-before-ban` flags (8 by default), so a single
  detection can never ban anyone.
- **Kick animation** (kicks only, never bans). First a brief screen flash made with title packets: a band of solid
  blocks cycling through `kick-animation.flash-colors` for `flash-ticks` ticks (1.8 titles cannot cover the whole
  screen, so it is a wide band across the middle). Then the sound plays and the `&e&lKICKED` title appears with the
  reason as subtitle. They are disconnected after `kick-animation.duration` ticks. Blindness and nausea can be
  added through `screen-effect` (`FLASH`, `BLINDNESS`, `NAUSEA`, any combination, or `NONE`). The
  animation runs on the scheduler, never blocking the main thread. A second kick during the animation is ignored, a
  player who quits mid-animation is cleaned up, and `wasabi.bypass.animation` skips it.
- **Bans** can be permanent or temporary. They are stored persistently with reason, staff member, date, expiry and
  ID, and they are enforced at pre-login with the configurable `ban-message`. The default screen is
  `You are banned from this server` / `Reason` / `Ban Information` / `» Staff` / `» Date` /
  `Please read the server rules!` (temporary bans add duration and remaining time; placeholders `%player% %reason%
  %staff% %date% %duration% %remaining% %expires% %id%`). Banning someone who is already banned is refused (unban
  first), so duplicate bans cannot exist. `/wasabi unban` lifts a ban and keeps it in the history.
- **Public broadcast.** After a ban, every player sees:
  `&aA player has been removed from your game.` / `&eUse /report to keep the server fair!`
  The banned player's name is never revealed. Broadcasts have a 5 s cooldown, so several bans at once produce one
  message. Optionally, only holders of `wasabi.broadcast` see it.
- **Freeze.** A frozen player cannot move, act, take damage or use commands (except those listed in
  `freeze.allowed-commands`). The freeze survives reconnects and restarts. Staff are told when a frozen player logs
  out, and `freeze.quit-command` can run, for example, an automatic ban. Frozen players get slowness and are
  surrounded by ice particles (`freeze.slowness`, `freeze.particles`).
- **Replays.** Wasabi keeps the last 30 seconds of every player (position, rotation, arm swings, attacks and who was
  hit, sneaking, 20 samples a second) and keeps a copy for 15 minutes after the player leaves, so kicked or banned
  players can still be reviewed. `/wasabi replay <player>` (or the GUI's Replay button) first checks whether they
  flagged at all in the recording. Without flags it says so and only plays when you click "Replay anyway". Otherwise
  it rebuilds **the whole fight**: the suspect (green name) and everyone they hit, were hit by or stood within 10
  blocks of (up to 6, `replay.*`) appear as ghosts in their skins and gear that only you can see. Hits flash and
  play the hit sound on whoever was hit. Playback starts 4 seconds before the first flag.

  **The replay plays on a private stage, not in the live game.** Wasabi copies the part of the map the fight
  happened in (everyone's path plus 14 blocks, at most 96 x 48 x 96) into an empty world (`wasabi_replays`), and
  only the blocks that can be seen: a block is copied when one of its sides touches air or something see-through.
  A survival-games fight on a hillside becomes a floating diorama of that hillside. Nobody walks through the scene,
  nobody sees you, and two staff watching at once each get their own stage. The sky matches the time of day of
  the fight. Blocks are read from chunk snapshots, worked out off the main thread and placed in batches
  (`replay.stage.*`). They are removed when the replay ends.

  **Controls are a hotbar**, not chat: play / pause, back 5 s, next flag, speed (0.25x to 4x; right-click faster,
  left-click slower), camera (free or through the suspect's eyes), the flag list (a menu; click a flag to jump to
  it), restart and exit. Your inventory is saved to disk first and given back afterwards, also after a crash. A
  flag shows as a title and a particle burst and is marked on the action-bar timeline; chat stays quiet
  (`replay.flags-in-chat`). Your location and game mode are restored afterwards. If you use
  `staff.spectate-mode: SPECTATOR`, the hotbar cannot be clicked, so the chat controls are shown instead.

## Developer API

```java
WasabiAPI api = WasabiProvider.get();       // or Bukkit's ServicesManager: WasabiAPI.class
double vl = api.getViolationLevel(player, "Speed");
api.clearViolations(player, null);           // all checks
api.kick(player, "Reason", "MyPlugin");
api.ban(uuid, name, "Reason", TimeUnit.DAYS.toMillis(7), "MyPlugin"); // -1 = permanent
api.registerCheck(new MyCheck());            // extends dev.wasabi.detection.Check
```

Other methods: `getChecks`, `getCheck`, `getViolations`, `getPing`, `getTrust`, `isFrozen`, `isBanned`,
`getActiveBan`, `unban`, `isAlertsOnly`, `setCheckEnabled(check, enabled, persist)`,
`setCheckSilent(check, silent, persist)`, `freeze`, `thaw`, and `getPlayerInfo(player)`, which returns an immutable
snapshot (ping, jitter, client brand, total and per-check violations, session flags, trust, frozen, sensitivity). Calls that change state must be made from the main thread.

Events (`dev.wasabi.api.events`), all on the main thread:

| Event | Cancellable | Notes |
|---|---|---|
| `WasabiFlagEvent` | yes | `setVlAdded()` to change the weight |
| `WasabiPunishEvent` | yes | automatic kick, ban or command |
| `WasabiBanEvent` | yes | `setReason()`, `setDurationMs()` |
| `WasabiUnbanEvent` | no | |
| `WasabiFreezeEvent` | yes | freeze and thaw |

A custom check extends `Check` (`super("Name", CheckCategory.MOVEMENT, "description", false)`) and implements one or
more of these interfaces:

- `MoveCheck`: every predicted movement packet, with the full `MoveResult`
- `PacketCheck`: raw packets; returning `false` cancels the packet
- `AttackCheck`: attacks, with lag-compensated target positions
- `EventCheck`: Bukkit events

Its settings are read from `checks.<category>.<name>`, with defaults from `CheckSettings` when the section is
missing.

## Testing strategy

**Automated (offline).** `build.bat test` / `./build.sh test` runs nine programs that need no server:

- `SimTest` checks the movement simulator against known vanilla 1.8.9 values: the jump arc tick by tick (including
  the 0.005 apex cutoff), steady walk / sprint / sneak speed, walking direction, and ice speed.
- `EngineTest` drives the full `PredictionEngine` with a simulated honest 1.8 client. The client uses random
  inputs, jumps, rotations, and the 0.03 position-omission rule, over 5 × 2000 ticks; the test requires zero moves
  over the Speed threshold. It then drives the engine with a 1.2× and a 1.5× speed-modified client, which must be
  detected. This test found and fixed a real false positive: the motion re-synchronisation after omitted position
  ticks.

- `CoreTest` covers the transaction-confirmed entity windows and the randomised-clicker / smoothed-aim statistics.
- `CheatTest` runs every new lettered type against the behaviour of the cheat family it targets *and* against a
  randomised vanilla client: 20 000 vanilla ticks in the real 1.8.9 packet order (with every packet of a tick arriving
  in the same millisecond) must produce no KillAura F/G, NoSlow A, Sprint D or BadPackets H flag; 300 honest jumps,
  head-hitters and ledge drops with hits no Criticals flag; 20 000 vanilla block clicks at extreme coordinates no
  Scaffold (B) rejection; and the cheat patterns (packet autoblock, NCP NoSlow, SuperKnockback, sneak toggles,
  Verus / Ghostly / BlocksMC disabler packets, packet and mini-jump criticals, NoGround, unslowed eating, made-up
  hit vectors) must be flagged.

- `MLTest` trains the combat model on simulated fights (20 profiles), evaluated on held-out players: no legit
  player flagged, every blatant cheater caught, most humanised ones caught. It also tests left-out cheat families,
  real and simulated fights mixed, and that a saved model reloads with identical scores.

- `AimTest` runs 400 simulated human fighters (25+ hours) and one aimbot per Aim type: no human may be flagged
  and each aimbot must be caught.
- `EvidenceTest` exports a scripted fight as an Evidence File: the page must embed the data, compute reach and aim
  error, escape hostile text, anonymise when asked and carry a hash that detects edits.
- `InsightTest` covers server calibration (population percentiles, suggested tolerances) and cheat signatures.
- `NetworkTest` runs the Wasabi network end to end: protocol validation, signed models, and a real collector that
  receives uploads over HTTP from four honest servers and one poisoning server, screens out the poisoner and
  publishes a signed model that verifies.

**Manual (on a test server).** Before switching to enforcement mode, test with legitimate players while watching
`/wasabi verbose`:

1. Movement: sprint-jumping on flat ground, under ceilings, up stairs, slabs, snow layers and carpets; ice and
   packed ice (also under a block); soul sand; webs; ladders and vines; water and lava, with and without Depth
   Strider; slime blocks; fences and walls; doors and trapdoors; Speed II, Slowness and Jump Boost; eating while
   walking; boats and minecarts; `/tp` and ender pearls; knockback from players, arrows and explosions; placing and
   breaking blocks under your own feet.
2. Lag: test at 200 to 300 ms latency (for example with clumsy on Windows or `tc netem` on Linux), and with
   artificial server lag. Expect no punishments, and at most rare low-VL verbose output.
3. Combat: PvP at 3 blocks against moving targets, with a high-latency attacker, while blocking with a sword, and
   with a bow.
4. Building: fast legit bridging (shift-bridging, god-bridging), fast mining with Efficiency V and Haste II.
5. Staff features: alerts and hover, verbose, kick animation (including quitting mid-animation), temporary and
   permanent bans and their expiry, the ban message at login, unban, the broadcast (5 s dedupe, no name), freeze and
   rejoin, the GUI, `/wasabi reload` with a broken config, and a SQLite failure fallback.
6. Then, on a private test server only, check detection with the cheat clients you want to cover. Record which
   checks fire and at what VL, and tune `alert-threshold` and the punishment rungs from those numbers.

Run in alerts-only mode on production for a while before you enable enforcement.

## Known limitations

These are stated plainly rather than presented as working:

- **Partly verified on a live server.** The plugin boots on Paper 1.8.8 (the `lab/` test server) with all 61
  checks, the packet layer and SQLite storage active, and the console commands work. Earlier lab sessions with a
  real client confirmed Speed / AirMovement / Hitbox detections against a hacked client. The GUI, replays, the kick
  flash, KillAura post-timing, ghost replays, replay stages, the staff hub, AutoMod, reports, bot tests, AimLock,
  combat mitigation, ban waves and the new lettered types (Criticals, NoSlow, Disabler, KillAura F/G, Scaffold B/C,
  GroundSpoof B, Sprint D, BadPackets H, Velocity B) are new and have
  only been compiled and boot-tested; try them in game on the lab server before relying on them.
- **Lettered types are only as good as their rule.** Packet criticals that also land properly, NoSlow modes that only
  reduce the slow-down a little (below the 0.03 tolerance), scaffolds that send a correct click point together with
  real rotations, and disablers that only send packets the vanilla client also sends are not caught by these types.
  Scaffold (C) needs the look ray to be reconstructed within 0.04 blocks; `hit-point-tolerance` widens it if a
  client mod changes the eye position.
- **Packet layer needs `v1_8_R3`.** On another server version, packet-based checks are disabled and Wasabi says so.
  Event-based checks keep working (FastBreak via block events, chat, commands, InstantEat, GameModeAbuse and
  others).
- **Small speed boosts.** A per-tick tolerance of 0.03 blocks means that speed modifications below about 10 % can go
  undetected tick by tick. This is a deliberate trade-off against false positives.
- **Uncertain moves are not checked precisely.** Recently changed blocks, unloaded chunks, potion changes, being
  pushed by entities, and slime blocks after knockback are either skipped or only bounded loosely. Cheats that
  operate only in those windows are harder to catch.
- **Xray** is statistical (ratio of valuable ores among blocks mined below Y 40). It can only inform staff and never
  punishes. For prevention, enable Spigot's anti-xray (`spigot.yml` → `anti-xray`).
- **AimAssist and RepetitiveBehavior** are experimental. Mouse-grid analysis is affected by sensitivity changes and
  OptiFine zoom, so they are verbose-only by default and never punish.
- **AutoClicker** only analyses consistency between 9 and 14 CPS. At higher CPS, 50 ms tick quantisation makes
  legitimate clicking look regular. Above `max-cps`, plain CPS limits apply.
- **PingSpoof** detects delayed or fabricated keep-alives and withheld transactions. A client that delays *both*
  keep-alives and transactions consistently just looks like a high-latency connection. Wasabi compensates for
  latency instead of trusting the ping.
- **AutoBot** can only see bots that skip the vanilla client-settings / brand handshake, or that announce a brand in
  `flagged-brands`. Good bots that mimic the vanilla handshake are indistinguishable at this level.
- **ViaVersion / newer clients.** Physics and packets are modelled for 1.8.x clients only.
- **Replays** do not record block changes: the stage is copied from the map as it is when the replay starts, so
  blocks placed or broken since the fight show in their current state. Signs, banners and heads lose their text
  and skins, and entities (mobs, item frames, dropped items) are not copied. Gear is what each
  player wore when the replay was captured, not what they held at every moment. Hits are shown from the attack
  packets; whether the server accepted each hit is not recorded. Only the last 30 seconds are kept.
- **Bot tests** spawn the bot with the default skin and a random name, which is in the tab list for 1.5 seconds
  (needed for the client to render a player). Auras that filter by tab list, invisibility or "only fight back"
  ignore it.
- **Vanish** cannot hide you from the player count in the server list (Bukkit 1.8 has no API for it), and anything
  you say in chat still shows.
- **Ban waves** delay automatic bans by design. A queued cheater stays online until the wave (mitigated).
- **KillAura post-timing** relies on packet arrival times measured on the server. Connections that deliver packets
  in clumps produce no samples (rather than false ones), so a cheater on a very unstable connection can evade it.

## License

Wasabi is free software under the [GNU General Public License v3.0](LICENSE). You may use, study, change and
share it; if you distribute a modified version, you must release its source under the same license.
