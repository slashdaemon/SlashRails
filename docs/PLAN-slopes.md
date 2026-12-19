# SlashRails — slope smoothing — Plan

Goal: smoothing works on track that climbs and descends. A run continues through vanilla
ascending rails instead of stopping at them. The sharp bends where flat track meets a 45° ramp
are rounded into vertical curves, and the cart rides that profile with vanilla-equivalent slope
physics. The rules that hold today keep holding: the rails stay real vanilla blocks, redstone
rails keep working, and removing the mod leaves the world intact.

Requested by a player on CurseForge ("compatibility with rails that go up … smooth them out").
It is the first item on the `CLAUDE.md` "Later" list and step 3 of `RESEARCH.md` §5.

---

## 1. Evidence

### 1.1 Vanilla (decompiled 1.21.11 `OldMinecartBehavior`, `RailState`, `BaseRailBlock`; 1.21.1 matches)

- **Slope shapes.** `ASCENDING_EAST/WEST/NORTH/SOUTH` are straight only. A slope cannot be a
  corner (MC-7857, Works As Intended). Any climb is a straight stretch of one or more ascending
  rails between flat rails.
- **Connections.** A slope forms only on a straight rail, and only when a rail sits at
  `neighbour.above()`. `ASCENDING_EAST` links `west` (same y) and `east.above()`. Neighbour lookup
  tries `pos`, `pos.above()` and `pos.below()`, so a flat rail links down to the rail one block
  below it, and that lower rail is the one that turns ascending.
- **Support.** A slope breaks if the block below it, or the block on its high side, cannot support
  it. The block just past the top of every ramp is therefore solid. It is also the support of the
  upper flat rail.
- **Surface height.** Flat: `blockY + 1/16`. Ascending: `blockY + 1/16 + t`, where t (0..1) is the
  horizontal progress toward the high side. The model's plane runs from 1/16 to 17/16.
- **Physics per tick on a slope:**
  - `slideSpeed = 1/128` (×0.2 in water) is added to horizontal velocity toward the low end.
  - Horizontal speed is capped at 2, then the cart is moved **horizontally**: `move()` gets
    y = 0, capped at max speed and scaled ×0.75 with a passenger. On a 45° ramp the cart covers
    one block of plan distance per unit of speed.
  - y is snapped to the rail line. `applyNaturalSlowdown` zeroes y velocity, so gravity never
    builds up on rails.
  - After the slowdown, an energy term `(oldY − newY) × 0.05` is added to horizontal speed.
  - NeoForge routes the slide constant through `getSlopeAdjustment()` (default 1/128).
- **Minecart Improvements** (`NewMinecartBehavior`, experimental) has different slope rules. That
  behaviour is already left to vanilla on smoothed runs, and it stays that way.

### 1.1a Per band (S0, decompiled with `slashrails-testkit decompile` on mbp)

Bands read: 1.20.1 Fabric and Forge, 1.20.4 NeoForge, 1.21.1 Fabric and NeoForge, 1.21.2 Fabric,
1.21.3 NeoForge, 1.21.11 Fabric, 26.1.2 NeoForge, 26.3 Fabric.

| | ≤1.21.1 Fabric | Forge 1.20.1, NeoForge 20.4–21.1 | 1.21.2+ Fabric | NeoForge 21.3–26.x |
|---|---|---|---|---|
| Physics live in | `AbstractMinecart.moveAlongTrack` | same | `OldMinecartBehavior.moveAlongTrack` | same |
| Slide per tick | 1/128 constant | `getSlopeAdjustment()` (per cart, default 1/128) | 1/128 constant | 1/128 constant (hook gone) |
| Water | slide ×0.2 | same | same | same |
| Rail shape read by | the shape property | `getRailDirection(state, level, pos, cart)` | the shape property | `getRailDirection(…, cart)` |
| Slope test | `RailShape.isAscending()` | `isAscending()` | `RailShape.isSlope()` | `isSlope()` |
| Slope forming | `RailState` | `RailState` + `canMakeSlopes` / `isFlexibleRail` | `RailState` | same as Forge/NeoForge |

The same in every band:
- the energy term `(oldY − newY) × 0.05` comes after `applyNaturalSlowdown`;
- the rail surface is `blockY + 0.0625` (+ t on a slope) in `getPos`;
- horizontal speed is capped at 2, and the move is horizontal only;
- max rail speed is 0.4 per tick (0.2 in water). Through 1.21.1 it is written as 8/20 and 4/20.

What this means for the build (carried into S3 and S5):
- **`isAscending` → `isSlope`** is a pure rename: add it to a `gradle/renames.gradle` set for
  1.21.2+ (beside `mc1211`).
- **Slide constant:** a `Platform.slopeSlide(cart)` hook. Fabric and NeoForge 21.3+ return 1/128;
  Forge 1.20.1 and NeoForge 20.4–21.1 call the cart's `getSlopeAdjustment()`, so modded carts
  that tune it keep their behaviour on curves. That is a loader variant in the existing core
  variants, not a new `compat/` axis.
- **Rail shape:** a `Platform.railShape(state, level, pos)` hook. Forge and NeoForge go through
  `getRailDirection(…, null)`, Fabric through the property. `RailGeometry.shape` uses it, so
  run detection sees modded rails the way the loader's physics do. Today `RailGeometry` reads the
  property on every loader: this existing gap gets closed at the same time.
- **Slope forming:** detection follows actual connections (the neighbour's shape and position),
  so `canMakeSlopes` and `isFlexibleRail` need no hook. They only decide what shape a rail takes
  when placed, and that shape is what the walk reads.

### 1.2 The codebase

Everything assumes one height per run today:

- **`RunDetector`** stops at slopes (`Failure.SLOPED`). **`RailGeometry.exits`** returns null for
  `ASCENDING_*`.
- **`RailNode`** has plan exits only. **`CurveFitter.validate`** rejects neighbours at different y.
- **`CurveFitter`** smooths x and z only. Every sample keeps the target's y.
- **`SmoothCurve`** arc length is 3D but flat in practice. `project()` ignores y, which is fine
  until a run overlaps itself in plan (a helix).
- **`CurveRide`** sets y velocity to 0 and applies no slope force. Its offset checks are horizontal.
- **`Clearance`** checks dy 0..1 beside each rail. It has no headroom check.
- **`RunWire` and the NBT store** use one byte per rail: exits `a*4+b` (0..15) plus 16 for tight.
  Bits 32 to 128 are free.
- **The renderers already use 3D:**
  - `TrackMesh` takes each quad corner's y from the curve.
  - `CartPose` returns 3D points, and the vanilla renderer derives pitch from `getPosOffs(±0.3)`.
  - Quads are tagged `Direction.UP` (Fabric `nominalFace`, NeoForge `setDirection`), which can
    shade tilted quads like flat ones.
- **NeoForge** registers payloads with registrar version `"1"`. **Fabric** detects the mod by
  channel presence, and the `vanilla-required` variant disconnects clients without the channel.
- **The self-test** has an "entering from vanilla track up a ramp" fixture. It relies on the run
  stopping at the slope, which stops being true.

### 1.3 Prior art and reference

- **Create:** a straight climb needs about 4 blocks of run per block of rise
  (`max(rise<4 ? 4·rise : 3·rise, 6)`). It rejects slopes that start on a turn and ascending
  S-curves.
- **MTR:** builds its height profile from parabolas, or from vertical arcs joined by a constant
  grade.
- **Splinecart:** applies a downhill pull along the tangent (`−heading.y × 0.04`).
- **Railway practice:** vertical curves are parabolic. Their minimum length scales with grade
  change × v² / allowed vertical acceleration.
- **Applied to Minecraft** (gravity 0.04 b/t², cart at 0.4 b/t): a crest stays below lift-off
  when it has at least 4 blocks of curve per 1.0 of grade change. That agrees with Create's rule.
  Carts snap to the track, so this is a comfort target, not a derail limit.

## 2. The central constraint: crests

A smooth curve over a **valley** (flat → up) lies above the vanilla line. That is harmless as
long as there is headroom. A smooth curve over a **crest** (up → flat) lies **below** the vanilla
line, and just past the top edge sits the solid support block of the upper flat rail. The track
surface can drop by at most the 1/16 that vanilla rails float above the floor without sinking
into that block.

A curve that stays exactly level on the plateau cannot round the crest at all. It would have to
rise above the ramp line and never rejoin it. So:

- On the **plateau side**, the dip is bounded by 1/16. The curve reaches level within about a
  tenth of a block past the edge.
- On the **ramp side**, the dip may go down to the ramp block's floor. Under a ramp's surface is
  the rail block's own empty space, and the support block sits below that. This is where nearly
  all of the crest's rounding happens. A 3-block ramp gives a crest of about 3 blocks.
- **Valleys** round on both sides, bounded above by headroom.

These bounds come from rail geometry alone (the y of each rail block and its shape), so server
and client compute them identically without extra data. Headroom needs the world, so it is
measured on the server and synced as a per-rail flag, the way `tight` is today.

Short ramps (1–2 blocks) can't reach the 4-blocks-per-grade target inside these bounds. On those,
the whole ramp becomes the transition and the fitter does the best the bounds allow. The visual
gain is still large: there is no instant 45° kink.

## 3. Design

### 3.1 Data model (core)

- **`RailNode`** gains a rise: 0 for flat, or the exit that is one block higher on an ascending
  rail. Exits stay plan directions. Neighbour validation accepts a ±1 y step only where the shapes
  say so (the vanilla connection rule in §1.1).
- **Vanilla path.** Today's plan path (edge midpoint to edge midpoint), plus a vanilla height per
  sample: flat at `y + 1/16`, ramp linear from `y + 1/16` to `y + 17/16`.

### 3.2 Fitting

- **Plan view.** Unchanged for flat rails. Ascending rails are first fitted as **tight**
  (tolerance 0.005), so the curve stays on their axis and run ends and ramp entries stay on the
  vanilla line. S9 then lifts that rule so diagonal climbs and spirals become one 3D curve. Both
  are in the first release (D2).
- **Height profile.** A separate 1D Whittaker smoothing of vanilla height against **plan arc
  length**, with asymmetric per-sample bounds:
  - lower = the floor of the rail block that owns the sample (dip ≤ 1/16 on flat rails, more
    inside ramp blocks);
  - upper = vanilla height + lift, where lift ≤ 0.5, or ≤ 0.2 on rails flagged low-headroom.
  - It uses the same reweight-then-clamp loop as the plan fit, with its own λ, tuned toward the
    4-blocks-per-grade target.
- **Arc length stays horizontal.** Vanilla moves carts by plan distance on slopes, so the ride,
  rail intervals (`railStart/railEnd`), `railIndexAt` and the wire format keep meaning what they
  mean today. `pointAt(s)` returns (x(s), h(s), z(s)). `tangentAt(s)` becomes a true 3D tangent,
  and a new `gradeAt(s)` gives dh/ds.
- **Flat runs must not move.** A run with no ascending rails produces a bit-identical curve to
  0.3.x. Saved runs in existing worlds and the client/server determinism both depend on it.
- **Ends.** An open end may be a ramp. It is pinned at its vanilla edge height with the vanilla
  grade, so leaving onto vanilla track is seamless.
- **Projection with y.** `project()` breaks ties on height. Without that, a run that overlaps
  itself in plan (a helix) has no unique nearest point. A search with no hint (`NaN`) uses 3D
  distance.

### 3.3 Detection

- **`RailGeometry`:** ascending shapes get exits plus a rise direction. `step()` takes the y
  change.
- **`RunDetector` walk:**
  - from an exit, try the same y, then y+1 (if this rail rises that way), then y−1 (a rail there
    rising back toward us);
  - check that the neighbour connects back, mirroring `RailState`.
  - `SLOPED` goes away for clicks on a ramp. `NOTHING_TO_SMOOTH` becomes "no corner and no grade
    change".
- **`Clearance`** becomes 3D:
  - on ascending rails, the side check covers dy 0..2;
  - a new headroom check looks for any collision box above the cart's top at the rail
    (surface + 0.7), plus whatever lift margin is allowed. It sets the low-headroom flag.
  - unloaded chunks still count as blocked.
- **The tool preview** runs the same detection on the client, so it follows automatically.

### 3.4 Storage and wire

- **Per-rail byte:** bit 32 = ascending, with the high exit encoded by bit 64 (exit a or exit b).
  Bit 128 = low headroom.
- **Saves.** Runs with any slope are written under a new list key (for example `SlopeRuns`), and
  flat runs keep the old key and layout. A downgraded mod then loads the flat runs and ignores the
  slope runs (those rails just render vanilla), instead of feeding a sloped run to a fitter that
  throws.
- **Network.** The protocol bumps: NeoForge registrar `"2"` (`nfnet-payload1204`/core-legacy
  included), and a new Fabric/Forge channel id. An old client then reads as "mod missing" and gets
  the existing disconnect path, rather than receiving sloped runs it can't fit. Clear text on that
  disconnect: "update SlashRails".

### 3.5 Riding (`CurveRide`)

- **Signed velocity.** Speed becomes signed along +s (today it is a speed plus a sign), so a cart
  stopped on a slope rolls back. Vanilla does this too.
- **Slope force.** `slide = (1/128) × grade(s)` per tick toward downhill, ×0.2 in water, with the
  NeoForge `getSlopeAdjustment` hook where it exists. On a ramp's straight middle (grade 1) this
  equals vanilla. In a transition it ramps smoothly.
- **Same order as vanilla:** slide, cap, horizontal move along the curve, snap y to `h(s)`,
  natural slowdown, then the energy term `(oldY − newY) × 0.05`. Then powered, detector and
  activator handling, as today.
- **Offset checks** (`MAX_OFFSET`) gain a vertical bound. The progress check stays in plan.
- **Moving with collision.** `cart.move` with collision near a crest must not read as "blocked":
  the dip is ≤ 1/16, so the box only grazes. The spike (S1) confirms this, or y is snapped without
  collision.
- **Rail lookup.** `getCurrentBlockPosOrRailBelow` can land on a non-rail block where the curve
  lifts in a valley. `stepOffRail` already covers that path. The self-test proves it.
- **Leaving at a sloped open end** carries on along the 3D end tangent, and vanilla resnaps the
  next tick.

### 3.6 Client

- **`CartPose`:** works as is, and pitch comes from the 3D points. The slot lookup tries y, y−1
  and y+1, since the curve can sit in a neighbouring block.
- **`TrackMesh`:**
  - quads follow `h(s)` already. Slices over a ramp extend 1/16 above their block, as vanilla's do.
  - the normal and shade of tilted quads: set the geometric normal rather than plain `UP`, so
    ramps are lit like vanilla ramps. This needs a check per loader (FRAPI computes normals from
    geometry when none is given; NeoForge needs a look at `BakedQuad`).
- **`CurveOverlay`/`CurveLines`:** already 3D. Confirm that gizmos draw sloped lines on
  1.21.11+.
- **Server-only mode (26.2 Fabric, Polymer):** vanilla clients see vanilla slopes. Their rider
  follows the server's smoothed height, while the vanilla cart model snaps to the rail. The model
  pitch snaps at kinks and the rider can sit up to the lift bound above or below the model. Check
  this in the spike, and accept it or keep it as a known limit.

## 4. Steps (dependency-ordered)

All testing runs through the **`slashrails-testkit`** skill (T0) on fleet nodes, never on this
PC. Each step names the testkit mode it needs.

### T0 — `slashrails-testkit` skill

No dependencies. It runs in parallel with S0 and must be in place before S1. It follows the
pattern of the other product testkits (`corecurriculum-testkit`, `streamcraft-testkit`). The
source lives in this repo, junction-linked into `~/.claude/skills/`.

- **Node handling:** picks a free fleet node and takes a lease (`fleet` skill), ships the working
  tree as a git bundle, and builds there with the right JDK (21; 25 for the nested 26.x builds).
- **Modes**, wrapping the existing scripts:
  - `core`: the JUnit suite;
  - `selftest <band…|all>`: `selftest.sh`, one band at a time, never beside a build;
  - `visual <band…>`: `visualtest.sh`, opens a client, so it asks first;
  - `persist`, `mp`: `persist-test.sh`, `mp-test.sh`;
  - `prodtest [--jar]`: `prodtest.py`;
  - `server-only`: the 26.2 Polymer build with a vanilla client.
- **Report:** a PASS/FAIL table per band and case, with logs and screenshots pulled back.
- **Golden curves:** captures and compares curve samples for the "flat runs must not move" check.
- **Cleanup:** removes `build/`, bundles, run folders and test worlds on the node afterwards,
  and reports the space freed.

### S0 — Vanilla per band

Read the slope code for each cart and loader generation: Forge 1.20.1 (SRG names, no
MixinExtras), Fabric/NeoForge ≤1.21.1 (`AbstractMinecart`), 1.21.2+ (`OldMinecartBehavior`) and
26.x. Confirm the slide constant, the order of the energy term, the water factor, NeoForge's
`getSlopeAdjustment`, and whether 26.x NeoForge (rail hooks removed) changed anything. Record any
band that differs as a `compat/` variant. Sources: Loom's mapped jars on the testkit's node.

*Done:* see §1.1a. No band changes the physics. The differences are the `isSlope` rename, the
Forge/NeoForge ≤21.1 `getSlopeAdjustment` hook, and Forge/NeoForge reading rail shape through
`getRailDirection`.

### S1 — Spike: the crest

Needs S0 and T0 (`selftest`, `visual`). One band (1.21.1 Fabric), a throwaway branch:

- a hard-coded height profile on a flat → 3-ramp → flat → 3-ramp-down hill;
- a ridden cart over it (does `cart.move` graze the support block at the crest?);
- one visual check of the crest and the tilted-quad shading.

This settles the two physical unknowns before the fitter is built: collision at a ≤1/16 dip, and
lighting.

Pass: the cart crosses the crest without stalling, and the track does not visibly sink into the
plateau block. Kill: if the collision can't be made benign, snap y without collision on smoothed
runs, and re-check that walls still stop carts.

### S2 — Core: model and fitter

Needs S1.

- **Code:** the `RailNode` rise, `validate`, the vanilla height path, the height-profile smoother
  with bounds, `SmoothCurve` with plan arc length, `h(s)`, `gradeAt` and y-aware projection.
- **JUnit fixtures:**
  - hill
  - valley
  - single-block bump
  - long ramp
  - ramp straight into a staircase
  - closed loop with a hill and a dip (a coaster)
  - ramp at an open end
  - tight-headroom valley
- **Properties checked:**
  - bounds hold at every sample;
  - grade ≤ 1 + ε;
  - grade change per block is reported (`SmoothnessReport`);
  - the transition length reaches 4 blocks per grade wherever the bounds allow;
  - the fit is deterministic;
  - a closed loop's height is periodic;
  - **every existing flat fixture yields a bit-identical curve to 0.3.x** (golden values captured
    first).
- **Run with:** testkit `core`; golden capture against the 0.3.1 tag.

*Done (`SlopeFit`, `SmoothCurve` height profile).* What the code taught:
- **`tangentAt` stays horizontal.** The mesh width and the cart's velocity are built from it;
  `gradeAt` and `tangent3At` carry the height.
- **Heights are read at each control point's projection onto the vanilla path,** not at the
  sample it started from: plan smoothing slides points along the track near corners.
- **A crest can only round by starting the climb early.** With the plateau dip held to 1/16, a
  curve tangent to the ramp line can round over at most 1/8 block. So the lower bound is the
  nearby floors less one block of fall per block of distance (1/16 under the ramp line near a
  crest), continuous, so it never forces a kink. The profile is curvature-minimal within its bounds
  (weak pull toward vanilla, an active set that holds and releases points at the bounds).
- **Lift is allowed** on ramps and within 2.5 blocks of a climb's foot (0.5), within 1.5 blocks
  past a crest (0.25), and 1/16 elsewhere, so plateaus don't float.
- **A dense check refits** wherever the cubic between control points dips into the block it is
  over.
- **Result (JUnit report):** pitch changes 10–20 degrees per tick (0.4 blocks) on 1- to 10-block
  ramps, against vanilla's 45 at once. Grade peaks at 1.2. Flat runs are bit-identical to 0.3.1.

### S3 — Detection and clearance

Needs S2. The `Platform.railShape` hook and the `isSlope` rename set (§1.1a). Ascending exits in `RailGeometry`, the up/down walk in `RunDetector`, the new
`NOTHING_TO_SMOOTH` rule, 3D `Clearance` with the headroom flag, and invalidation (`matches`
compares the rise too).

Remove the `slashrails.fail.sloped` key, or reword it for the remaining case (a modded rail
shape the walk can't read). There is one lang file today.

*Done.* `Platform.railShape` (Forge and both NeoForge cores use `getRailDirection(…, null)`);
`RailGeometry.node` reads the rise; `RunDetector` links neighbours with the same rule as
`CurveFitter.validate` (one block up past a high exit, one block down to a ramp rising back), and
`Config.smoothSlopes` (server, default true) stops the walk at ascending rails when off. The
`sloped` key now says slope smoothing is off on this server. No rename set was needed: the ramp
shapes are read by enum constant. `Clearance` returns tight and low headroom; it ignores the
blocks under the run's own rails (a ramp's high rail stands on a block beside the ramp), checks
one block higher beside ascending rails, and flags low headroom at y+1 (y+1..2 on a ramp). Two
pieces of S4 landed here because a sloped run must not be saved in a form 0.3.x misreads: the
per-rail byte (bits 32/64 rise, 128 low headroom, read with `& 0xFF`) in saves and the wire, and
sloped runs saved under `SlopeRuns`. Checked: 6 bands build, `golden check`, `selftest`
1.21.1-fabric and 26.2-neoforge 16/16.

### S4 — Storage and wire

Needs S2 and S3. The per-rail bits, the `SlopeRuns` save key, the NeoForge registrar bump in
every NeoForge core variant, the new Fabric/Forge channel id, and the disconnect text.

- **Persist test:** testkit `persist` with a sloped run.
- **Downgrade test:** a 0.3.1 jar on that world loads, keeps its flat runs and ignores the sloped
  one.

*Done.* Protocol 2: Fabric/Forge 1.20.1 channels and 1.20.2+ payload ids are `runs2` /
`remove_run2` (a 0.3 client lacks them and gets the existing "install SlashRails" disconnect),
Forge `PROTOCOL` and both NeoForge registrars are `"2"`. `RunsPayload` carries `slopes` (the
server's `smoothSlopes`); `ClientRuns.serverSlopes()` feeds the tool preview and resets on
disconnect. `TrackBuilder` is 3D (`TestTracks.Step`, pillars under raised rails, ascending shapes)
and `/slashrails testtrack hill|valley [ramp] [smooth]` exist (this part of S7 came forward: the
persist test needs a sloped run). New testkit verb `downgrade` (`scripts/downgrade-test.sh`):
`persist fabric`, then v0.3.1 built in a node worktree loads the world. Checked: persist (arc +
hill 3, 2 runs before and after a restart) and downgrade (0.3.1: 1 run, no errors) pass.

### S5 — Ride physics

Needs S2 and S4. The signed-velocity rewrite of `CurveRide.step`, the slope force, the energy
term, y snapping, the vertical offset bound, sloped open ends, and a cart stopped on a slope.
The `Platform.slopeSlide(cart)` hook from S0 (§1.1a) supplies the slide; `cart.isInWater()` is
the same call in every band.

*Done.* What the self-test taught (S7's fixtures came forward to measure it):
- **The slide is tied to the rail, not the curve's grade.** Grade-scaled slide spreads vanilla's
  1/128 a tick over the rounded ends, where a climbing cart is slowest, and cost about 0.05 of speed
  per hill. Now: while the rail that owns the cart's arc length is ascending, the full slide toward
  its low end, as vanilla. The energy term `(hOld - hNew) x 0.05` after the slowdown, turning the
  cart round when it goes negative, also as vanilla.
- **Rail effects come from the rail under the cart when the tick starts** (vanilla's
  `moveAlongTrack` gets the pre-move rail). 0.3.x used the rail after the move, which skipped one
  of three powered-rail boosts for a ridden cart (rider factor 0.75): every ridden ride with a
  powered start ended about 0.05 slower than vanilla, flat runs included. Fixed for all runs; end
  speeds now match vanilla within about 0.01 on flat and sloped fixtures.
- **"Blocked" needs something at the target.** The collision move stays (its side effects), but a
  short move only counts as hitting something when a box slimmed by 0.25 a side doesn't fit at the
  target, with its floor at the rail's support level on sloped runs (vanilla lifts a cart on a ramp
  by a block while it moves, so the block under the next rail up is never in its way). Scrapes at
  trench corners no longer stop a faster cart; a block on the track still does. S1's kill path was
  not needed.
- **Known difference:** a crest is rounded a few hundredths of a block over the plateau (S2, so the
  track doesn't sink into the top block's edge). A cart crawling over a plateau at under about
  0.002 blocks a tick stops at that hump, where vanilla would creep over the edge. The backwards
  hill fixture is 2 high so it tests the ride, not that edge.

### S6 — Client

Needs S2 and S4. The `CartPose` slot lookup, `TrackMesh` normals per loader variant (Fabric
`FabricQuads`, NeoForge/Forge model wrappers), and an overlay check.

*Done.* `CartPose` finds a cart on a sloped run by its slot at y, y-1 or y+1 (a cart on a ramp sits
up to a block over its rail), bounds the vertical offset at 1.5 like the ride, and extends past a
sloped open end along the end grade, so the model pitches with the curve. Every loader's rail model
wrapper already wraps all `BaseRailBlock` states, ascending ones included, and `TrackMesh` takes y
from the curve, so no mesh change was needed. Shading on the tilted quads (tagged `UP`, like
vanilla's 45° faces) looks right, so per-loader normals stayed out. The visual test (1.21.1 Fabric,
recorded) has eight slope shots: the vanilla and smoothed hill side on, a crest close-up, a valley,
three ride frames over the hill, and the tool preview on a ramp.

### S7 — Self-test fixtures and criteria

Needs S3, S5 and S6.

- **`TrackBuilder`** builds up and down steps (ramps with their support blocks) in `TestTracks`
  walks.
- **New cases:**
  - hill with enough speed (powered start);
  - hill without enough speed: rolls back and settles, as vanilla does;
  - valley coast;
  - booster ramp (powered rails on the slope);
  - detector rail on a ramp (lamp lights);
  - ramp inside a 1-high tunnel (headroom flag, no scrape);
  - closed coaster loop with a hill;
  - furnace cart over a hill;
  - ridden backwards over a hill.
- **Rework** "entering from vanilla track up a ramp": the ramp now joins the run. Keep its intent
  (crossing onto a curve mid-ride) with an approach the walk can't join, such as a rail run the
  cap leaves out, or replace it with the ramp-at-open-end case.
- **New pass criteria:**
  - a pitch-change-per-tick limit alongside the turn limit;
  - **speed parity**: the smoothed ride's speed at the end of a hill fixture is within a set
    margin of the vanilla ride, and it never stalls where vanilla gets over. Existing coasters
    must keep working.

*Done (with S5).* `TestTracks.Step`, 3D `TrackBuilder` (pillars, ascending shapes, options for no
powered start, powered ramps, a detector on a ramp, a roof, a powered loop) and the nine cases.
The ramp case keeps its fixture and smooths with `smoothSlopes` off for its run, which also covers
the toggle. Criteria: pitch change per tick at most 12 degrees (20 in the tunnel); where vanilla
reaches the end, the smoothed ride does, at a speed within max(0.05, 15%) of vanilla's (loops: it
laps, since vanilla's zigzag corners gain speed); where vanilla rolls back or stops, so does the
smoothed ride. Direction reversals reset the turn and pitch baselines. Every case prints end
speeds, and collision stops with where the cart ended. Note: a vanilla cart on a ramp moves a
block up (at the ramp's high end) before it drops onto the next rail down, so a 1-high tunnel's roof
must clear the rail tops on either side too: the fixture's roof is a block over the highest rail top
among a rail and its two neighbours. (A first roof, 2 high near ramps, still stopped vanilla mid-ramp,
so the case only checked that both stopped; fixed in S8, and now both reach the end, 0.458 vs 0.457.) First run, 1.21.1 Fabric:
max pitch change 4-12 degrees a tick (vanilla 26-44).

### S8 — All bands

Needs S7. All through the testkit: `selftest all` (every band, one at a time). `visual` adds
sloped shots (crest close-up, ride over a hill, tool preview on a ramp), run on a representative
set: 1.20.1 Forge, 1.21.1 Fabric/NeoForge, 1.21.5+ Fabric, 1.21.11 (gizmos) and 26.2. These open
client windows: ask first. Then `prodtest --all` as the release gate, and `server-only` on 26.2
Fabric with a vanilla client.

*Checkpoint.* Run on the S8 tree (before S9): `core`, `golden check`, `build all` (28 jars) and
`selftest all` on 15 bands, all 25/25 (1.20.1 Fabric and Forge through 1.21.5 Fabric, every
loader line). The remaining bands, `prodtest`, `visual`, `persist` and `downgrade` ran once on the
S9 tree instead (below), since S9 changes the same code. New on the way: the testkit's `review`
verb cuts the shareable video (Mojang screen to just before the window closes, cropped to the game
window); the tunnel fixture's roof was fixed so vanilla can ride it (S7 note).

### S9 — Ramps inside plan curves: diagonal climbs and spirals

Needs S8. Part of the first release (D2): diagonal climbs and spirals are what players build
first.

- Drop the "ascending rails are tight" rule, so a diagonal climb (ramp, corner, ramp, corner …)
  becomes one smooth 3D curve, and a helix becomes a spiral.
- This needs `Clearance` to test the swept cart volume at the curve's height, because the curve
  cuts across inner corner columns at mid-height, where the next step's support blocks are.
- Fixtures: diagonal climb, helix with y-aware projection, S-curve with a ramp in the middle.
- Tested with the testkit: `core`, `selftest all`, `visual` (ask first) and `prodtest`, the
  same gates as S8.

*Done.* What changed on the way:
- **Ramps are fitted freely in plan.** The "ascending rails are tight" rule is gone; on a diagonal
  climb the curve now turns no more sharply than on the same staircase laid flat (JUnit), and a
  ridden cart turns about 2 degrees a tick where vanilla turns about 70.
- **On sloped runs the swept cart box replaces the side check.** The flat-run check (any solid block
  in the 3x3 around a rail) marks rails tight on a guess, and around sloped track it guesses wrong:
  supports, pillars and the lap of a spiral above or below are near the track without being in the
  cart's way. A pillar beside a helix's lower lap made a stretch of an arc tight, and a tight arc is
  a zigzag (a 40-degree turn in one tick). Now the run is fitted and a cart box (0.98 x 0.7, 3 cm
  narrower a side, its floor where the ride puts it) is swept along the curve every 0.25 blocks;
  rails where it hits a block, and their neighbours, become tight and the run is refitted, up to
  three times. Flat runs keep the 0.3.x check, so their curves don't change. Low headroom is
  checked as before.
- **The height profile against plan arc length** means a point where the curve cuts an arc just
  before a ramp can sit up to 0.15 over the lift bound measured in its column (JUnit slack).
- **Fixtures:** `diagonalClimb` (corner, ramp, corner, climbing north-east), `helixDown` (four
  sides with a ramp each, radius-4 arcs, laps four blocks apart; the last lap leaves south, since
  an exit east would run too close under the first side), `sCurveRamp`; in JUnit, `testtrack
  climb|helix|rampcurve` and three self-test cases with turn limit 8, pitch limit 12 and speed
  parity. The helix is built higher when it would reach bedrock, and stands on single support
  blocks: under full pillars a vanilla cart scrapes the pillar beside its lower lap and loses
  speed (vanilla 0.575 against smoothed 0.723 at the end), which is the fixture, not the ride; on
  single blocks the two end within 0.01. The finish check now also needs the end rail's height (a
  helix passes over its own exit).
- First run, 1.21.1 Fabric: diagonal climb turn 2.1 deg/tick (vanilla 71.5), pitch change 6.3
  (vanilla 32.5), end speed 0.303 vs 0.277; helix 4.5 (85.1), 11.3 (43.3), 0.716 vs 0.723;
  S-curve with a ramp 2.9 (79.8), 7.1 (44.2), 0.321 vs 0.315.
- Gates on the S9 tree: `core` 49 tests and `golden check` pass; `build all` 28 jars; `selftest
  all` 28/28 bands, 28/28 cases each; `prodtest --all` 30/30, including 26.2 Fabric server-only
  (log line, AutoHost pack); `persist` on Fabric and NeoForge; `downgrade` (0.3.1 loads the world,
  keeps the flat run, ignores the sloped one); `visual default` 6/6 bands, 23 shots each, recorded
  and cut into a review video. The ramp tool-preview shot first aimed from out of reach (no target,
  no preview); it now aims from 4 blocks and shows the preview over the hill.

### S10 — Docs and release

Needs S9.

- README, both store descriptions (drop "Flat track only"), CHANGELOG, and the scope paragraph in
  `CLAUDE.md`.
- Release notes go to the owner for sign-off.
- Publishing follows the usual rules (GitHub Actions for CurseForge, no deploy without approval).
- Afterwards, a reply on the CurseForge comment.

## 5. Pass / kill criteria (whole feature)

- **Pass:**
  - every existing self-test case still passes, and flat curves are unchanged;
  - all new slope cases pass on every band;
  - speed parity holds on the hill fixtures;
  - prodtest is green;
  - crests and valleys look rounded in the visual test, with no track sunk into blocks.
- **Kill or descope:**
  - if crest collision or lighting can't be made clean, ship valley rounding plus "runs continue
    through slopes" (ramps drawn straight, transitions only where the bounds allow);
  - if speed parity can't be met, keep vanilla's exact height profile on ramps (no vertical
    rounding) and smooth only the plan view across them.

## 6. Decisions (owner)

- **D1 — Toggle: yes, on by default.** A server config key turns slope smoothing off, so runs
  stop at slopes as in 0.3.x. The tool preview reads it from the server's snapshot so the
  preview matches. Set up in S3 (detection) and S4 (snapshot).
- **D2 — Scope: straight ramps, diagonal climbs and spirals, all in the first release.** S9 is
  required, not optional. Players are expected to ask for climbs and spirals right away.
- **D3 — Existing runs: no migration.** Runs next to a ramp stay as they are after the update.
  Re-smoothing them (revert, then click again) extends them over the slope. A line in the release
  notes says so.
- **D4 — Protocol: bump it.** Old clients are refused with "update SlashRails" (S4).

## 7. Not in this plan

**Connecting two tracks with a curve** (the commenter's second ask) is a separate feature. In
the form that keeps the vanilla-blocks rule, you pick two track ends, the tool lays real vanilla
rails along the best staircase between them (from the inventory in survival), then smooths the
new run. It depends on this plan only for slopes (a connector between ends at different heights).
It gets its own plan once the commenter confirms what they meant.
