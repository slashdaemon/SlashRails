package com.slashrails.run;

import com.slashrails.core.CurveFitter;
import com.slashrails.core.Pt;
import com.slashrails.core.RailNode;
import com.slashrails.core.SmoothCurve;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which rails have room for the cart to leave the vanilla line.
 *
 * <p><b>Tight</b>: a vanilla cart is 0.98 wide and rides dead centre, so a wall, a tunnel or a lamp
 * right beside the track is fine for vanilla but would scrape a curve that swings sideways. On a
 * flat run a rail is tight when any block around it (at rail and cart height) has a collision shape;
 * the run's own rails and the blocks they stand on don't count.
 *
 * <p><b>Low headroom</b>: a block just above the cart's top (a 1-high tunnel, or 2-high over a
 * ramp) leaves no room for a curve that rises above the vanilla line, as it does at the foot of a
 * climb. The fitter lifts the curve less there.
 *
 * <p>Both spread to the neighbouring rails, since the cart body is longer than one block. A block in
 * an unloaded chunk counts as blocked: smoothing never loads chunks.
 *
 * <p><b>Swept volume</b> (sloped runs, in place of the check above): a curve that cuts across a
 * diagonal climb or round a spiral passes over other columns at heights vanilla never uses, and the
 * blocks around a sloped run (supports, pillars, the lap above or below) are often near the track
 * without being in the cart's way. So the run is fitted and a cart box is swept along the curve;
 * rails where it hits a block (and their neighbours) become tight and the run is fitted again, up
 * to {@link #SWEEP_ROUNDS} times. Only the server does this; the final flags go over the wire, so
 * clients fit the same curve without looking at the world. Flat runs skip it (their curves stay as
 * in 0.3.x).
 */
public final class Clearance {

    /** Per rail, parallel to the run's nodes. */
    public record Result(boolean[] tight, boolean[] lowHeadroom) {
    }

    static final int SWEEP_ROUNDS = 3;
    /** Sampling step along the curve, in blocks of plan distance. */
    static final double SWEEP_STEP = 0.25;
    /**
     * The vanilla cart's box (0.98 wide, 0.7 tall), 3 cm narrower a side: a curve a hair off the
     * vanilla line next to a wall would otherwise count as a hit (the ride itself tolerates scrapes
     * of up to {@code CurveRide.SCRAPE}).
     */
    static final double CART_HALF = 0.49 - 0.03;
    static final double CART_HEIGHT = 0.7 - 0.01;

    /** The self-test sets this to hear why rails were marked tight; null otherwise. */
    public static java.util.function.Consumer<String> trace;

    private Clearance() {
    }

    public static Result compute(Level level, List<RailNode> nodes, boolean closed) {
        int n = nodes.size();
        Set<BlockPos> own = new HashSet<>();
        Set<BlockPos> supports = new HashSet<>();
        for (RailNode r : nodes) {
            BlockPos p = RailGeometry.pos(r);
            own.add(p);
            supports.add(p.below());
        }

        boolean sloped = false;
        for (RailNode r : nodes) sloped |= r.ascending();
        boolean[] blocked = new boolean[n];
        boolean[] low = new boolean[n];
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int i = 0; i < n; i++) {
            RailNode r = nodes.get(i);
            // Sloped runs skip this guess and sweep the cart box along the fitted curve instead.
            if (!sloped) blocked[i] = sideBlocked(level, r, own, supports, i, p);
            if (r.ascending()) {
                // The vanilla cart's top reaches y+1.76 at the high end: y+1 must be clear for
                // vanilla to ride, y+2 for the curve to rise.
                for (int dy = 1; dy <= 2 && !low[i]; dy++) {
                    p.set(r.x(), r.y() + dy, r.z());
                    low[i] = !own.contains(p) && solid(level, p);
                }
            } else {
                p.set(r.x(), r.y() + 1, r.z());
                low[i] = !own.contains(p) && solid(level, p);
            }
        }
        Result room = new Result(spread(blocked, closed), spread(low, closed));
        return sloped ? sweep(level, nodes, closed, room) : room;
    }

    /** Fit, sweep a cart box along the curve, mark the rails where it hits tight, fit again. */
    static Result sweep(Level level, List<RailNode> nodes, boolean closed, Result room) {
        int n = nodes.size();
        boolean[] tight = room.tight().clone();
        for (int round = 0; round < SWEEP_ROUNDS; round++) {
            SmoothCurve c = CurveFitter.fit(nodes, closed, tight, room.lowHeadroom());
            boolean[] hit = new boolean[n];
            boolean any = false;
            double len = c.length();
            for (double s = 0; s <= len; s += SWEEP_STEP) {
                int i = c.railIndexAt(s);
                if (tight[i] || hit[i]) continue;
                if (!fits(level, c.pointAt(s), nodes.get(i))) {
                    hit[i] = true;
                    any = true;
                    if (trace != null) {
                        Pt q = c.pointAt(s);
                        trace.accept(String.format(java.util.Locale.ROOT, "rail %d swept round %d at s=%.2f (%.2f, %.2f, %.2f)",
                                i, round, s, q.x(), q.y(), q.z()));
                    }
                }
            }
            if (!any) break;
            boolean[] add = spread(hit, closed);
            for (int j = 0; j < n; j++) tight[j] |= add[j];
        }
        return new Result(tight, room.lowHeadroom());
    }

    /**
     * Whether a cart box at curve point {@code p} is clear of blocks. Its floor is where the ride
     * puts it ({@code CurveRide.roomAt}): on a ramp a vanilla cart moves a block up, at the ramp's
     * high end, so the block under the next rail up is never in its way.
     */
    private static boolean fits(Level level, Pt p, RailNode rail) {
        double floor = Math.max(p.y(), rail.y() + (rail.ascending() ? 1 : 0)) + 0.01;
        AABB box = new AABB(p.x() - CART_HALF, floor, p.z() - CART_HALF, p.x() + CART_HALF, floor + CART_HEIGHT,
                p.z() + CART_HALF);
        if (!level.isLoaded(BlockPos.containing(box.minX, floor, box.minZ))
                || !level.isLoaded(BlockPos.containing(box.maxX, floor, box.maxZ))
                || !level.isLoaded(BlockPos.containing(box.minX, floor, box.maxZ))
                || !level.isLoaded(BlockPos.containing(box.maxX, floor, box.minZ))) {
            return false;
        }
        // Block shapes only (rails have none): a parked cart or a mob is not part of the track.
        for (VoxelShape shape : level.getBlockCollisions(null, box)) {
            if (!shape.isEmpty()) {
                if (trace != null) trace.accept("  hits " + shape.bounds());
                return false;
            }
        }
        return true;
    }

    private static boolean sideBlocked(Level level, RailNode r, Set<BlockPos> own, Set<BlockPos> supports, int i,
                                       BlockPos.MutableBlockPos p) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int dy = 0; dy <= 1; dy++) {
                    p.set(r.x() + dx, r.y() + dy, r.z() + dz);
                    if (own.contains(p) || supports.contains(p)) continue;
                    if (solid(level, p)) {
                        if (trace != null) trace.accept("rail " + i + " side " + p.toShortString() + " " + level.getBlockState(p));
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // Never read into an unloaded chunk: getBlockState would load (or generate) it on the server
    // thread. A run can end on a chunk edge, since RunDetector stops at unloaded chunks. Unknown
    // counts as blocked: the curve keeps to the vanilla line.
    private static boolean solid(Level level, BlockPos p) {
        if (!level.isLoaded(p)) return true;
        BlockState s = level.getBlockState(p);
        return !s.getCollisionShape(level, p).isEmpty();
    }

    private static boolean[] spread(boolean[] marked, boolean closed) {
        int n = marked.length;
        boolean[] out = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (!marked[i]) continue;
            for (int k = -1; k <= 1; k++) {
                int j = i + k;
                if (closed) j = (j + n) % n;
                if (j >= 0 && j < n) out[j] = true;
            }
        }
        return out;
    }
}
