# SlashRails

**Rail curves that are actually curves. Build a gentle staircase of rails, use the Track Smoother, and it becomes one real curve: drawn smooth and ridden smooth, in a vanilla minecart, on the rails you already built.**

Players have been asking for this for over a decade. A long, gentle curve built from vanilla rails comes out as a zigzag of corner rails. It looks jagged, and the ride over it wiggles left and right, snapping the cart's heading at every step.

Other fixes tackle one half. Resource packs make 45° runs *look* straight, but the ride still zigzags. Ride tweaks smooth the cart, but the track still looks like a staircase. Curve mods give you smooth track, but with their own track blocks. SlashRails does both halves on the rails you already have:

- **Looks smooth.** The staircase is drawn as one continuous curve, with each rail's own texture.
- **Rides smooth.** Vanilla minecarts follow the curve instead of the zigzag.
- **Any gentle angle**, not just 45°. A 1:2, 1:3, 1:8 staircase, a wide arc, an S-bend or a full loop all smooth.
- **Hills and spirals too.** Runs carry on up and down ramps: the top of a hill and the bottom of a valley are rounded, and a staircase that climbs as it turns, or a spiral, becomes one curve that turns and climbs at once.
- **No new blocks, no special carts, no experimental toggles.** Your rails stay vanilla rails. Remove the mod and the world is exactly as you built it.
- **Minecraft 1.20.1 to 26.3** — Fabric on every version, plus NeoForge and Forge (see Compatibility).

![A vanilla 1:3 rail staircase](https://raw.githubusercontent.com/slashdaemon/SlashRails/master/docs/images/staircase-vanilla.png)

![The same staircase after the Track Smoother](https://raw.githubusercontent.com/slashdaemon/SlashRails/master/docs/images/staircase-smoothed.png)

## How to use it

1. Craft a **Track Smoother**: rail, iron ingot and stick on a diagonal, with the stick at the bottom left. It's also in the Tools & Utilities creative tab.
2. Hold it and look at a rail. A green line previews the curve it would make.
3. Use it on the rail. The whole connected run of rails, hills included, becomes one smooth curve.
4. Use it again on a smoothed rail to turn the run back into vanilla rails.

Lay the route with ordinary rails first — a gentle staircase for a gentle curve. SlashRails follows what you built; it doesn't invent a new route. Already have a zigzag railway? Walk up to it and smooth it.

![The green preview line while holding the Track Smoother](https://raw.githubusercontent.com/slashdaemon/SlashRails/master/docs/images/tool-preview.png)

## Still vanilla underneath

- **The rails are real vanilla rails.** Powered, detector and activator rails inside a smoothed run keep working. Remove the mod and your world is exactly as you built it.
- **The carts are ordinary minecarts.** No special cart, nothing extra to craft. Vanilla speed, friction, powered-rail boost and braking all apply along the curve.
- **Tight spots stay safe.** Where blocks sit right beside the track (a tunnel, a wall, a lamp), the curve keeps to the vanilla line so carts don't scrape.
- **Carts climb like vanilla carts.** They slow going up, speed up coming down, and roll back if they can't make a hill.
- **Breaking any rail in a smoothed run** turns that run back into vanilla rails.
- **Loops work.** A closed circle of rails smooths into one continuous loop.
- **Saved with the world** and synced to every player on the server.

![A minecart riding a smoothed curve](https://raw.githubusercontent.com/slashdaemon/SlashRails/master/docs/images/riding.png)

![A smoothed loop of rails](https://raw.githubusercontent.com/slashdaemon/SlashRails/master/docs/images/loop.png)

## How much smoother?

The built-in self-test rides a cart over each track shape, first on vanilla rails and then smoothed, and records the sharpest change of direction the cart makes in a single tick:

| Track | Vanilla | Smoothed |
|---|---|---|
| Staircase 1:2 | 79.5° | 2.1° |
| Staircase 1:4 | 73.0° | 1.6° |
| Staircase 1:8 | 79.5° | 1.7° |
| Quarter circle, radius 16 | 78.9° | 1.3° |
| S-bend, radius 10 | 79.8° | 2.5° |
| Loop, radius 10 | 78.6° | 1.7° |
| Diagonal climb (turns and climbs) | 71.5° | 2.1° |
| Spiral, 2 laps down | 85.1° | 4.5° |
| S-bend with a ramp | 79.8° | 2.9° |

## Installation

SlashRails is needed on **both the server and every client**, with one exception: on **Minecraft 26.2 with Fabric**, the server can run it alone (see below).

1. Drop the JAR matching your Minecraft version and loader into `mods/`: `-fabric`, `-neoforge` or `-forge`.
2. On Fabric, add Fabric API. NeoForge and Forge need nothing extra.
3. Start the game or server.

### Server-only on 26.2 Fabric

The 26.2 Fabric file also works on a server whose players don't have SlashRails:

- Players without the mod can join. They see the Track Smoother as a stick with its own icon (from the server resource pack), can use it, and ride the curves.
- They see the original zigzag rails, and the cart model still steps from rail to rail while it travels along the curve.
- Players who do have the mod see the curved track as usual.
- For the icon and text, the server needs Polymer's resource-pack hosting turned on (`config/polymer/auto-host.json`). Without it, players without the mod see a plain stick with English text.

## Compatibility

- **Fabric** (with Fabric API) — every Minecraft version from 1.20.1 to 26.3.
- **NeoForge** — 1.20.4, and every version from 1.20.6 to 26.3 (26.3 as beta, like NeoForge 26.3 itself).
- **Forge** — 1.20.1. The same file also runs on NeoForge 1.20.1.
- **Sodium** — tested with 0.6.13 on 1.21.1, both loaders.
- **Iris** — tested with 1.8.8 and a shader pack on 1.21.1 Fabric.

## Configuration

`config/slashrails.properties` is created on first launch:

| Key | Side | Default | Meaning |
|---|---|---|---|
| `maxRunLength` | server | 512 | Longest run the Track Smoother will smooth, in rails |
| `opOnlyTool` | server | false | Only operators can use the Track Smoother |
| `toolPreview` | client | true | Show the green preview line while holding the tool |
| `debugOverlay` | client | false | Draw every smoothed run's centre line |
| `smoothSlopes` | server | true | Smooth runs over ramps; `false` stops runs at slopes, as before 0.4.0 |
| `allowVanillaClients` | server | true | 26.2 Fabric only: let players without SlashRails join |
| `cartSyncTicks` | server | 1 | 26.2 Fabric only: how often carts on curves send their position to players without the mod, in ticks (3 = vanilla) |

## Operator commands

| Command | Effect |
|---|---|
| `/slashrails list` | Count the smoothed runs and rails in the current dimension |
| `/slashrails testtrack <kind> [size] [smooth]` | Build a test track shape |
| `/slashrails probe` | Measure the ride you're on |
| `/slashrails selftest` | Ride every test shape vanilla and smoothed, and report pass/fail |

## Known limitations

- **A single sharp 90° corner** can only be rounded a little — it stays a tight turn.
- **Self-driving modded trains** (Choo Choo's locomotives, for example) are drawn on the curve, facing along it, while their own physics run on the rails underneath. Long carts sit like two-bogie carriages; set their length in `cartLengths` in `config/slashrails.properties` if a mod's carts aren't listed.
- **Players without SlashRails** on a 26.2 Fabric server-only setup see self-driving modded carts on the original rail line.

## Source & links

- **GitHub** (source, issues): https://github.com/slashdaemon/SlashRails
- **License**: CC-BY-4.0

---

SlashRails is made by The Block Academy. Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
