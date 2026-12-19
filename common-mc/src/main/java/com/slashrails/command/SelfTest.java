package com.slashrails.command;

import com.slashrails.SlashRails;
import com.slashrails.core.Dir;
import com.slashrails.core.RailNode;
import com.slashrails.ride.CartKind;
import com.slashrails.ride.CartRide;
import com.slashrails.run.RunService;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Unattended end-to-end check, runnable from a dedicated server console: for each fixture, ride a
 * loaded cart over the vanilla track, then over the smoothed track, and compare. A smoothed ride
 * passes when the cart never leaves the rails, reaches the far end (or laps a loop), stays within
 * the fixture's turn limit per tick, and trips the detector rail's lamp. Cases over hills and
 * valleys also hold the change in pitch per tick to a limit, and must match the vanilla ride: reach
 * the end where vanilla does (at a speed within max(0.05, 15%) of vanilla's), and roll back where
 * vanilla rolls back.
 */
public final class SelfTest {

    /**
     * @param cart the cart that rides: a ridden minecart; an empty hopper cart (lighter, 0.96
     *             friction: it coasts to a stop, so it only has to stay on the curve, not finish); or
     *             a fuelled furnace cart (no rider; its push has to follow the curve)
     */
    private record Case(String name, List<TestTracks.Step> steps, boolean closed, double turnLimit, boolean trench,
                        CartKind cart, boolean ramp, boolean reverse, TrackBuilder.Options options, double pitchLimit,
                        boolean parity, boolean flatOnly) {
        Case(String name, List<Dir> steps, boolean closed, double turnLimit) {
            this(name, steps, closed, turnLimit, false, CartKind.RIDDEN, false, false);
        }

        Case(String name, List<Dir> steps, boolean closed, double turnLimit, boolean trench, CartKind cart,
             boolean ramp, boolean reverse) {
            this(name, TestTracks.flat(steps), closed, turnLimit, trench, cart, ramp, reverse,
                    new TrackBuilder.Options(trench, ramp, false, false, false, false, false), Double.NaN, false, ramp);
        }

        /** A case over hills or valleys: pitch limit and parity with the vanilla ride. */
        static Case slope(String name, List<TestTracks.Step> steps, boolean closed, CartKind cart, boolean reverse,
                          TrackBuilder.Options options) {
            return new Case(name, steps, closed, Double.NaN, false, cart, false, reverse, options, PITCH_LIMIT, true,
                    false);
        }

        boolean hopper() {
            return cart == CartKind.HOPPER;
        }
    }

    /** Most pitch change per tick on a smoothed hill or valley (vanilla snaps 45 degrees at once). */
    private static final double PITCH_LIMIT = 12;
    /** Under a low roof the curve may barely rise above the vanilla line, so it bends harder. */
    private static final double TUNNEL_PITCH_LIMIT = 20;
    private static final TrackBuilder.Options PLAIN = TrackBuilder.Options.NONE;

    private static Case withTurn(Case c, double limit) {
        return new Case(c.name(), c.steps(), c.closed(), limit, c.trench(), c.cart(), c.ramp(), c.reverse(),
                c.options(), c.pitchLimit(), c.parity(), c.flatOnly());
    }

    private static Case withPitch(Case c, double limit) {
        return new Case(c.name(), c.steps(), c.closed(), c.turnLimit(), c.trench(), c.cart(), c.ramp(), c.reverse(),
                c.options(), limit, c.parity(), c.flatOnly());
    }

    private enum Phase { VANILLA, SMOOTH }

    private static final class Ride {
        AbstractMinecart cart;
        ArmorStand rider;
        Vec3 last;
        double lastHeading = Double.NaN;
        double maxTurn;
        double lastPitch = Double.NaN;
        double lastDx, lastDz;
        double maxPitch;
        double maxY = Double.NEGATIVE_INFINITY;
        double endSpeed;
        int slowTicks;
        int blockedAtStart;
        boolean rolledBack;
        String worstAt = "";
        double travelled;
        int ticks;
        int offRails;
        int onCurve;
        boolean lampLit;
        boolean reached;
    }

    private static final int TIMEOUT = 900;

    private static SelfTest running;

    private final CommandSourceStack source;
    private final ServerLevel level;
    private final BlockPos origin;
    private final List<Case> cases = new ArrayList<>();
    private final List<String> results = new ArrayList<>();
    private int caseIndex;
    private Phase phase;
    private TrackBuilder.Fixture fixture;
    private Ride ride;
    private double vanillaTurn;
    private double vanillaPitch;
    private boolean vanillaReached;
    private boolean vanillaRolledBack;
    private double vanillaEndSpeed;
    private String vanillaEnd = "";
    private boolean savedSlopes;
    private int passed;
    private final List<long[]> forced = new ArrayList<>();

    private SelfTest(CommandSourceStack source) {
        this.source = source;
        this.level = source.getLevel();
        this.origin = BlockPos.containing(source.getPosition()).offset(6, 0, 6);
        cases.add(new Case("staircase 1:2", TestTracks.staircase(2, 6), false, 5));
        cases.add(new Case("staircase 1:4", TestTracks.staircase(4, 6), false, 5));
        cases.add(new Case("staircase 1:8", TestTracks.staircase(8, 4), false, 5));
        cases.add(new Case("diagonal", TestTracks.diagonal(10), false, 8));
        cases.add(new Case("arc r=16", TestTracks.arc(16), false, 6));
        cases.add(new Case("s-curve r=10", TestTracks.sCurve(10), false, 8));
        cases.add(new Case("loop r=10", TestTracks.loop(10), true, 8));
        cases.add(new Case("90-degree corner", TestTracks.corner(), false, Double.NaN));
        // In the walled middle the cart must keep to the vanilla line: it may turn sharply there but
        // must not scrape the walls, stall or derail.
        cases.add(new Case("staircase 1:3 in a trench", TestTracks.staircase(3, 8), false, Double.NaN, true, CartKind.RIDDEN, false, false));
        cases.add(new Case("hopper cart, staircase 1:2", TestTracks.staircase(2, 6), false, 5, false, CartKind.HOPPER, false, false));
        // A furnace cart turns its push to follow its motion; through a bend the push must follow the curve.
        cases.add(new Case("furnace cart, arc r=16", TestTracks.arc(16), false, 6, false, CartKind.FURNACE, false, false));
        cases.add(new Case("furnace cart, loop r=10", TestTracks.loop(10), true, 8, false, CartKind.FURNACE, false, false));
        cases.add(new Case("entering from vanilla track up a ramp", TestTracks.staircase(3, 6), false, 5, false, CartKind.RIDDEN, true, false));
        cases.add(new Case("staircase 1:3 ridden backwards", TestTracks.staircase(3, 6), false, 5, false, CartKind.RIDDEN, false, true));
        // Slopes. Each is ridden vanilla first; the smoothed ride has to match it.
        cases.add(Case.slope("hill 3, powered start", TestTracks.hill(3, 4), false, CartKind.RIDDEN, false, PLAIN));
        cases.add(Case.slope("hill 8 without enough speed (rolls back)", TestTracks.hill(8, 2), false, CartKind.RIDDEN,
                false, new TrackBuilder.Options(false, false, true, false, false, false, false)));
        cases.add(Case.slope("valley 3, coasting", TestTracks.valley(3, 4), false, CartKind.RIDDEN, false, PLAIN));
        cases.add(Case.slope("booster ramp, hill 4", TestTracks.hill(4, 4), false, CartKind.RIDDEN, false,
                new TrackBuilder.Options(false, false, true, true, false, false, false)));
        cases.add(Case.slope("detector rail on a ramp", TestTracks.hill(3, 4), false, CartKind.RIDDEN, false,
                new TrackBuilder.Options(false, false, false, false, true, false, false)));
        cases.add(withPitch(Case.slope("valley 3 in a 1-high tunnel", TestTracks.valley(3, 6), false, CartKind.RIDDEN,
                false, new TrackBuilder.Options(false, false, false, false, false, true, false)), TUNNEL_PITCH_LIMIT));
        cases.add(Case.slope("coaster loop with a hill", TestTracks.coaster(6), true, CartKind.RIDDEN, false,
                new TrackBuilder.Options(false, false, false, false, false, false, true)));
        cases.add(Case.slope("furnace cart over a hill", TestTracks.hill(2, 4), false, CartKind.FURNACE, false, PLAIN));
        // Backwards there is no powered rail before the climb: a 3-high hill leaves a vanilla cart
        // crawling over the top at under 0.002 blocks a tick, where the curve's crest rounding (a few
        // hundredths over the plateau) stops it. A 2-high hill tests the ride, not that knife edge.
        cases.add(Case.slope("hill 2 ridden backwards", TestTracks.hill(2, 4), false, CartKind.RIDDEN, true, PLAIN));
        // Ramps inside plan curves: the curve cuts across them, checked by the swept cart box.
        cases.add(withTurn(Case.slope("diagonal climb", TestTracks.diagonalClimb(3), false, CartKind.RIDDEN, false,
                PLAIN), 8));
        cases.add(withTurn(Case.slope("helix down, 2 laps", TestTracks.helixDown(4, 2), false, CartKind.RIDDEN, false,
                PLAIN), 8));
        cases.add(withTurn(Case.slope("s-curve with a ramp", TestTracks.sCurveRamp(10), false, CartKind.RIDDEN, false,
                PLAIN), 8));
    }

    static boolean start(CommandSourceStack source) {
        if (running != null) return false;
        running = new SelfTest(source);
        running.begin(Phase.VANILLA);
        return true;
    }

    public static void tick(MinecraftServer server) {
        if (running == null) return;
        if (running.breakCheckTicks > 0) {
            running.breakCheckStep();
            return;
        }
        if (running.edgeCheckTicks > 0) {
            running.edgeCheckStep();
            return;
        }
        running.step();
    }

    // ---- breaking a smoothed rail reverts its run ------------------------------------------

    private boolean breakChecked;
    private int breakCheckTicks;
    private BlockPos breakFirst;

    private void startBreakCheck() {
        fixture = TrackBuilder.build(level, origin, TestTracks.staircase(3, 4), false);
        forceChunks(true);
        RailNode first = fixture.nodes().get(0);
        breakFirst = new BlockPos(first.x(), first.y(), first.z());
        RunService.smooth(level, breakFirst);
        RailNode mid = fixture.nodes().get(fixture.nodes().size() / 2);
        level.destroyBlock(new BlockPos(mid.x(), mid.y(), mid.z()), false);
        breakCheckTicks = 3; // the revert happens at the end of the next server tick
    }

    private void breakCheckStep() {
        if (--breakCheckTicks > 0) return;
        boolean reverted = com.slashrails.run.SmoothRunRegistry.get(level).runAt(breakFirst) == null;
        String line = (reverted ? "PASS" : "FAIL") + " breaking a smoothed rail reverts its run";
        if (reverted) passed++;
        results.add(line);
        say(line);
        fixture.clear(level, 3);
        forceChunks(false);
        startEdgeCheck();
    }

    // ---- smoothing at the edge of the loaded area never loads a chunk ------------------------

    private static final int EDGE_WAIT = 600;
    private int edgeCheckTicks;
    private int edgeWaited;
    private int edgeChunkX, edgeChunkZ, edgeX;
    private long[] edgeForced;

    /**
     * A run that ends on the last loaded block column: the chunk beyond it must stay unloaded while
     * the run is smoothed (Clearance reads one block around every rail). One forced chunk keeps a 5x5
     * area of chunks fully loaded; the track ends on the east edge of that area.
     */
    private void startEdgeCheck() {
        int fcx = (origin.getX() >> 4) + 64, fcz = origin.getZ() >> 4;
        level.setChunkForced(fcx, fcz, true);
        edgeForced = new long[]{fcx, fcz};
        edgeChunkX = fcx + 3;
        edgeChunkZ = fcz;
        edgeX = ((fcx + 2) << 4) + 15;
        List<Dir> steps = TestTracks.staircase(2, 2);
        int east = 0;
        for (Dir d : steps) if (d == Dir.EAST) east++;
        // openNodes: the last rail sits east of the origin by the number of east steps.
        BlockPos at = new BlockPos(edgeX - east, origin.getY(), (fcz << 4) + 12);
        fixture = TrackBuilder.build(level, at, steps, false);
        edgeWaited = 0;
        edgeCheckTicks = 1; // building touched the next chunk; wait for it to drop out of the loaded set
    }

    private void edgeCheckStep() {
        if (level.hasChunk(edgeChunkX, edgeChunkZ) && ++edgeWaited < EDGE_WAIT) return;
        edgeCheckTicks = 0;
        String line;
        boolean ok = false;
        if (level.hasChunk(edgeChunkX, edgeChunkZ)) {
            line = "FAIL smoothing at the edge of the loaded area: INCONCLUSIVE, the next chunk never unloaded";
        } else {
            RailNode first = fixture.nodes().get(0);
            BlockPos firstPos = new BlockPos(first.x(), first.y(), first.z());
            RunService.smooth(level, firstPos);
            com.slashrails.run.SmoothRun run = com.slashrails.run.SmoothRunRegistry.get(level).runAt(firstPos);
            boolean stillUnloaded = !level.hasChunk(edgeChunkX, edgeChunkZ);
            // The run may list its rails from either end: find the edge rail by position.
            boolean edgeTight = false;
            if (run != null) {
                for (int i = 0; i < run.size(); i++) {
                    if (run.rail(i).getX() == edgeX) edgeTight = run.tight(i);
                }
            }
            ok = run != null && stillUnloaded && edgeTight;
            line = String.format("%s smoothing at the edge of the loaded area: %s, next chunk %s, edge rail %s",
                    ok ? "PASS" : "FAIL", run == null ? "NOT SMOOTHED" : "smoothed " + run.size() + " rails",
                    stillUnloaded ? "stayed unloaded" : "WAS LOADED", edgeTight ? "tight" : "NOT TIGHT");
            RunService.revert(level, firstPos);
        }
        if (ok) passed++;
        results.add(line);
        say(line);
        // Clear only up to the edge: clearing beyond it would load the next chunk.
        TrackBuilder.clear(level, fixture.minX() - 3, fixture.minZ() - 3, fixture.maxX(), fixture.maxZ() + 3, fixture.y());
        level.setChunkForced((int) edgeForced[0], (int) edgeForced[1], false);
        int total = cases.size() + 2;
        say((passed == total ? "SELFTEST PASSED " : "SELFTEST FAILED ") + passed + "/" + total);
        running = null;
    }

    // ---- state machine --------------------------------------------------------------------

    private Case current() {
        return cases.get(caseIndex);
    }

    private void begin(Phase p) {
        phase = p;
        Case c = current();
        fixture = TrackBuilder.build3(level, origin, c.steps(), c.closed(), c.options());
        if (p == Phase.VANILLA) forceChunks(true);
        if (p == Phase.SMOOTH && c.flatOnly()) {
            // With slope smoothing off the run stops at the lead-in ramp, so the cart crosses from
            // vanilla rails onto the curve. This is also the check of the smoothSlopes toggle.
            savedSlopes = com.slashrails.Config.smoothSlopes;
            com.slashrails.Config.smoothSlopes = false;
        }
        if (p == Phase.SMOOTH) {
            RailNode n = fixture.nodes().get(0);
            List<String> why = new ArrayList<>();
            com.slashrails.run.Clearance.trace = why::add;
            RunService.smooth(level, new BlockPos(n.x(), n.y(), n.z()));
            com.slashrails.run.Clearance.trace = null;
            // Logged, not judged: which rails the clearance checks kept to the vanilla line, and why.
            for (int k = 0; k < Math.min(why.size(), 24); k++) {
                SlashRails.LOG.info("[selftest]   {}: {}", c.name(), why.get(k));
            }
            if (c.flatOnly()) com.slashrails.Config.smoothSlopes = savedSlopes;
        }
        ride = new Ride();
        ride.blockedAtStart = com.slashrails.ride.CurveRide.blockedStops;
        List<RailNode> ns = fixture.nodes();
        RailNode first = c.reverse() ? ns.get(ns.size() - 2) : ns.get(c.closed() ? 0 : 1);
        double sx = first.x() + 0.5, sy = first.y() + 0.0625, sz = first.z() + 0.5;
        if (fixture.rampStart() != null) {
            sx = fixture.rampStart().getX() + 0.5;
            sy = fixture.rampStart().getY() + 0.0625;
            sz = fixture.rampStart().getZ() + 0.5;
        }
        if (p == Phase.SMOOTH && fixture.rampStart() == null) {
            // Put the cart on the curve, as a cart arriving along the track would be.
            com.slashrails.run.SmoothRun run = com.slashrails.run.SmoothRunRegistry.get(level)
                    .runAt(new BlockPos(first.x(), first.y(), first.z()));
            if (run != null) {
                com.slashrails.core.SmoothCurve curve = run.curve();
                com.slashrails.core.Pt on = curve.pointAt(curve.project(sx, sy, sz, Double.NaN, 0));
                sx = on.x();
                sy = on.y();
                sz = on.z();
            }
        }
        AbstractMinecart cart = com.slashrails.ride.Carts.create(level, sx, sy, sz, c.cart());
        level.addFreshEntity(cart);
        ArmorStand rider = null;
        if (c.cart() == CartKind.RIDDEN) {
            rider = new ArmorStand(level, cart.getX(), cart.getY(), cart.getZ());
            level.addFreshEntity(rider);
            rider.startRiding(cart, true);
        }
        Dir d = fixture.startDir();
        if (c.reverse()) {
            RailNode last = ns.get(ns.size() - 1), prev = ns.get(ns.size() - 2);
            d = Dir.of(prev.x() - last.x(), prev.z() - last.z());
        }
        cart.setDeltaMovement(d.dx * 0.4, 0, d.dz * 0.4);
        if (c.cart() == CartKind.FURNACE) com.slashrails.ride.Carts.startFurnace(cart, d.dx, d.dz);
        ride.cart = cart;
        ride.rider = rider;
        ride.last = cart.position();
    }

    private void step() {
        Ride r = ride;
        AbstractMinecart cart = r.cart;
        r.ticks++;
        Vec3 pos = cart.position();
        double dx = pos.x - r.last.x, dz = pos.z - r.last.z;
        double moved = Math.sqrt(dx * dx + dz * dz);
        r.travelled += moved;
        if (moved > 0.02 && r.lastDx * dx + r.lastDz * dz < 0) {
            // The cart turned round (rolled back): a reversal is not a turn or a pitch change.
            r.lastHeading = Double.NaN;
            r.lastPitch = Double.NaN;
        }
        if (moved > 0.02) {
            r.lastDx = dx;
            r.lastDz = dz;
        }
        if (moved > 0.02 && !r.reached && r.ticks > 2) { // first ticks: the cart settles from its spawn point
            double heading = Math.toDegrees(Math.atan2(dz, dx));
            if (!Double.isNaN(r.lastHeading)) {
                double turn = Math.abs(heading - r.lastHeading) % 360;
                if (turn > 180) turn = 360 - turn;
                if (turn > r.maxTurn) {
                    r.maxTurn = turn;
                    CartRide cr = (CartRide) cart;
                    r.worstAt = String.format(" at (%.2f, %.2f) tick %d run %d s=%.2f", pos.x, pos.z, r.ticks,
                            cr.slashrails$runId(), cr.slashrails$s());
                }
            }
            r.lastHeading = heading;
        }
        double dy = pos.y - r.last.y;
        if (moved > 0.02 && !r.reached && r.ticks > 2) {
            double pitch = Math.toDegrees(Math.atan2(dy, moved));
            if (!Double.isNaN(r.lastPitch)) r.maxPitch = Math.max(r.maxPitch, Math.abs(pitch - r.lastPitch));
            r.lastPitch = pitch;
        }
        r.maxY = Math.max(r.maxY, pos.y);
        r.last = pos;
        if (((CartRide) cart).slashrails$runId() != 0) r.onCurve++;
        if (fixture.lamp() != null && level.getBlockState(fixture.lamp()).getValue(RedstoneLampBlock.LIT)) {
            r.lampLit = true;
        }

        Case c = current();
        List<RailNode> nodes = fixture.nodes();
        if (c.parity() && !c.closed() && !r.reached && r.maxY >= fixture.y() + 1) {
            // Climbed, then came back down past the second rail: it rolled back.
            RailNode back = c.reverse() ? nodes.get(nodes.size() - 2) : nodes.get(1);
            RailNode out = c.reverse() ? nodes.get(nodes.size() - 1) : nodes.get(0);
            double bx = out.x() - back.x(), bz = out.z() - back.z();
            if ((pos.x - (back.x() + 0.5)) * bx + (pos.z - (back.z() + 0.5)) * bz >= 0) r.rolledBack = true;
        }
        if (c.closed()) {
            if (r.travelled >= nodes.size() * 0.95) r.reached = true;
        } else {
            RailNode last = c.reverse() ? nodes.get(0) : nodes.get(nodes.size() - 1);
            RailNode prev = c.reverse() ? nodes.get(1) : nodes.get(nodes.size() - 2);
            // Past the middle of the last rail, heading out of the track, at its height (a helix
            // passes over its own exit).
            double ex = last.x() + 0.5 - (prev.x() + 0.5), ez = last.z() + 0.5 - (prev.z() + 0.5);
            double along = (pos.x - (last.x() + 0.5)) * ex + (pos.z - (last.z() + 0.5)) * ez;
            if (along >= 0 && Math.abs(pos.x - (last.x() + 0.5)) < 1.5 && Math.abs(pos.z - (last.z() + 0.5)) < 1.5
                    && Math.abs(pos.y - last.y()) < 1.5) {
                r.reached = true;
            }
        }
        if (!r.reached && !com.slashrails.ride.Carts.isOnRails(cart)) r.offRails++;

        // Stopped for good, not passing through zero speed at the top of a roll-back.
        r.slowTicks = cart.getDeltaMovement().horizontalDistanceSqr() < 1e-6 ? r.slowTicks + 1 : 0;
        boolean stalled = r.ticks > 40 && r.slowTicks >= 10;
        if (r.reached) r.endSpeed = cart.getDeltaMovement().horizontalDistance();
        if (r.reached || r.rolledBack || r.ticks >= TIMEOUT || stalled || !cart.isAlive()) finishPhase();
    }

    private void finishPhase() {
        Ride r = ride;
        r.cart.discard();
        if (r.rider != null) r.rider.discard();
        Case c = current();
        if (phase == Phase.VANILLA) {
            vanillaTurn = r.maxTurn;
            vanillaPitch = r.maxPitch;
            vanillaReached = r.reached;
            vanillaRolledBack = r.rolledBack;
            vanillaEndSpeed = r.endSpeed;
            Vec3 vat = r.cart.position();
            vanillaEnd = String.format("(%.2f, %.2f, %.2f) after %d ticks", vat.x, vat.y - fixture.y(), vat.z, r.ticks);
            begin(Phase.SMOOTH);
            return;
        }

        boolean turnOk = Double.isNaN(c.turnLimit()) || r.maxTurn <= c.turnLimit();
        boolean pitchOk = Double.isNaN(c.pitchLimit()) || r.maxPitch <= c.pitchLimit();
        boolean lampOk = fixture.lamp() == null || r.lampLit || (c.parity() && !vanillaReached);
        boolean finished = r.reached || c.hopper();
        if (c.hopper()) lampOk = true;
        String parity = r.reached && !c.closed() ? String.format("; end speed vanilla %.3f -> smoothed %.3f",
                vanillaEndSpeed, r.endSpeed) : "";
        boolean parityOk = true;
        if (c.parity()) {
            if (vanillaReached && c.closed()) {
                // Vanilla gains speed at every zigzag corner of an arc (its diagonal surge), so a
                // loop's lap speed isn't comparable: it only has to lap where vanilla laps.
                parityOk = r.reached;
            } else if (vanillaReached) {
                double tol = Math.max(0.05, 0.15 * vanillaEndSpeed);
                parityOk = r.reached && Math.abs(r.endSpeed - vanillaEndSpeed) <= tol;
                parity = String.format("; end speed vanilla %.3f -> smoothed %.3f (tolerance %.3f)%s", vanillaEndSpeed,
                        r.endSpeed, tol, parityOk ? "" : " MISMATCH");
            } else {
                finished = true;
                parityOk = !r.reached && r.rolledBack == vanillaRolledBack;
                parity = String.format("; vanilla %s at %s -> smoothed %s%s",
                        vanillaRolledBack ? "rolled back" : "stopped", vanillaEnd, r.reached ? "REACHED THE END"
                                : r.rolledBack ? "rolled back" : "stopped", parityOk ? "" : " MISMATCH");
            }
        }
        boolean ok = finished && r.offRails == 0 && turnOk && pitchOk && lampOk && parityOk && r.onCurve > 0;
        int blocked = com.slashrails.ride.CurveRide.blockedStops - r.blockedAtStart;
        if (blocked > 0 || !ok) {
            CartRide cr = (CartRide) r.cart;
            Vec3 at = r.cart.position();
            parity += String.format("; %d collision stops; ended at (%.2f, %.2f, %.2f) s=%.2f", blocked,
                    at.x, at.y - fixture.y(), at.z, cr.slashrails$s());
        }
        if (!ok && phase == Phase.SMOOTH) {
            // Which rails were kept to the vanilla line (walls, low roofs, the swept cart box).
            RailNode n0 = fixture.nodes().get(0);
            com.slashrails.run.SmoothRun run = com.slashrails.run.SmoothRunRegistry.get(level)
                    .runAt(new BlockPos(n0.x(), n0.y(), n0.z()));
            if (run != null) {
                StringBuilder t = new StringBuilder();
                for (int i = 0; i < run.size(); i++) {
                    if (!run.tight(i)) continue;
                    int j = i;
                    while (j + 1 < run.size() && run.tight(j + 1)) j++;
                    t.append(t.length() == 0 ? "" : ",").append(i == j ? Integer.toString(i) : i + "-" + j);
                    i = j;
                }
                parity += String.format("; run of %d rails, length %.2f, tight [%s]", run.size(), run.curve().length(), t);
            }
        }
        if (ok) passed++;
        String line = String.format("%s %s: vanilla max turn %.1f deg/tick -> smoothed %.1f deg/tick%s%s; "
                        + "%s, %d ticks off rails, %d ticks on curve, %s%s%s",
                ok ? "PASS" : "FAIL", c.name(), vanillaTurn, r.maxTurn, ok ? "" : r.worstAt,
                Double.isNaN(c.turnLimit()) ? "" : String.format(" (limit %.0f)", c.turnLimit()),
                r.reached ? (c.closed() ? "lapped" : "reached the end")
                        : r.rolledBack ? "rolled back" : "DID NOT FINISH (" + r.ticks + " ticks)",
                r.offRails, r.onCurve,
                fixture.lamp() == null ? "no detector" : (r.lampLit ? "detector lamp lit" : "DETECTOR LAMP NEVER LIT"),
                c.parity() || r.maxPitch > 0.5 ? String.format("; max pitch change vanilla %.1f -> smoothed %.1f deg/tick%s",
                        vanillaPitch, r.maxPitch, Double.isNaN(c.pitchLimit()) ? ""
                                : String.format(" (limit %.0f)", c.pitchLimit())) : "",
                parity);
        results.add(line);
        say(line);

        RailNode first = fixture.nodes().get(0);
        RunService.revert(level, new BlockPos(first.x(), first.y(), first.z()));
        fixture.clear(level, 3);
        forceChunks(false);

        caseIndex++;
        if (caseIndex < cases.size()) {
            begin(Phase.VANILLA);
        } else if (!breakChecked) {
            breakChecked = true;
            startBreakCheck();
        } else {
            String summary = (passed == cases.size() ? "SELFTEST PASSED " : "SELFTEST FAILED ") + passed + "/" + cases.size();
            say(summary);
            running = null;
        }
    }

    private void forceChunks(boolean force) {
        if (force) {
            forced.clear();
            for (int cx = (fixture.minX() - 4) >> 4; cx <= (fixture.maxX() + 4) >> 4; cx++) {
                for (int cz = (fixture.minZ() - 4) >> 4; cz <= (fixture.maxZ() + 4) >> 4; cz++) {
                    if (level.setChunkForced(cx, cz, true)) forced.add(new long[]{cx, cz});
                }
            }
        } else {
            for (long[] c : forced) level.setChunkForced((int) c[0], (int) c[1], false);
            forced.clear();
        }
    }

    private void say(String line) {
        SlashRails.LOG.info("[selftest] {}", line);
        source.sendSuccess(() -> Component.literal(line), true);
    }
}
