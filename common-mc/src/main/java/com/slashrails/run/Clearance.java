package com.slashrails.run;

import com.slashrails.core.RailNode;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which rails have room for the cart to leave the vanilla line.
 *
 * <p><b>Tight</b>: a vanilla cart is 0.98 wide and rides dead centre, so a wall, a tunnel or a lamp
 * right beside the track is fine for vanilla but would scrape a curve that swings sideways. A rail
 * is tight when any block around it (at rail and cart height, up to one block more on an ascending
 * rail) has a collision shape. The run's own rails and the blocks they stand on don't count.
 *
 * <p><b>Low headroom</b>: a block just above the cart's top (a 1-high tunnel, or 2-high over a
 * ramp) leaves no room for a curve that rises above the vanilla line, as it does at the foot of a
 * climb. The fitter lifts the curve less there.
 *
 * <p>Both spread to the neighbouring rails, since the cart body is longer than one block. A block in
 * an unloaded chunk counts as blocked: smoothing never loads chunks.
 */
public final class Clearance {

    /** Per rail, parallel to the run's nodes. */
    public record Result(boolean[] tight, boolean[] lowHeadroom) {
    }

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

        boolean[] blocked = new boolean[n];
        boolean[] low = new boolean[n];
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int i = 0; i < n; i++) {
            RailNode r = nodes.get(i);
            int top = r.ascending() ? 2 : 1;
            search:
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    for (int dy = 0; dy <= top; dy++) {
                        p.set(r.x() + dx, r.y() + dy, r.z() + dz);
                        if (own.contains(p) || supports.contains(p)) continue;
                        if (solid(level, p)) {
                            blocked[i] = true;
                            break search;
                        }
                    }
                }
            }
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
        return new Result(spread(blocked, closed), spread(low, closed));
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
