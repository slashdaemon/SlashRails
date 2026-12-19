## SlashRails 0.4.0

Smooth slopes. A smoothed run now carries on up and down hills, so the corners where flat track meets a ramp become rounded. Thanks to SomeoneFromPoland for asking on CurseForge.

**New**

- Ramps are part of the run. Use the Track Smoother anywhere on a track with hills and valleys, and the whole connected run is smoothed in one go: the crest of a hill and the bottom of a valley are rounded instead of bending sharply.
- Diagonal climbs and spirals. A staircase that climbs as it turns, or a spiral that goes down lap after lap, becomes one smooth curve that turns and climbs at the same time.
- Carts ride slopes like vanilla carts. They slow down going up, speed up going down, roll back if they're too slow to make a hill, and powered rails on a ramp push as usual. Over a smoothed hill a cart ends at about the same speed it would on the vanilla rails.
- The tool's green preview line follows the track over hills too.

**For server owners**

- A new setting in `config/slashrails.properties`: `smoothSlopes` (default `true`). Set it to `false` and runs stop at slopes, as in 0.3.

**Good to know**

- Track you smoothed before 0.4.0 doesn't change on its own. A run that used to stop at a ramp still stops there. Use the Track Smoother on it to turn it back into vanilla rails, then use it again to smooth it over the slope.
- The server and every player need 0.4.0. A player with 0.3 is asked to update when they join.
- Where the track runs close to blocks (a tunnel, the next lap of a spiral, a wall beside a ramp), the curve keeps to the vanilla line there, so carts don't scrape.
- Going back to 0.3.1 is safe: it keeps your flat smoothed runs, and the sloped ones turn back into vanilla rails.
- On a 26.2 Fabric server, players without SlashRails ride the smooth slopes too, but see the original rails, and the cart model steps from rail to rail.

**Tested**

- Automated ride test on every one of the 28 files, each on its own Minecraft version and loader: 28 tracks per version, including hills, valleys, a ramp in a 1-high tunnel, a detector rail and a booster on ramps, a furnace cart over a hill, a diagonal climb, a two-lap spiral and an S-bend with a ramp in it. Each is ridden on vanilla rails and again smoothed, and the smoothed ride must finish wherever vanilla does, at about the same speed.
- On a diagonal climb the cart turns about 2 degrees a tick, where on vanilla rails it jerks through about 70. On the spiral it's about 4 against 85.
- Every file was tested on a real server for its own Minecraft version and loader, and the smoothed track was checked in-game on 1.20.1 Forge, 1.21.1 Fabric and NeoForge, 1.21.5 Fabric, 1.21.11 Fabric and 26.2 Fabric, on macOS.
- Smoothed slopes survive a server restart on Fabric and NeoForge, and a world opened with 0.3.1 keeps its flat smoothed runs.
