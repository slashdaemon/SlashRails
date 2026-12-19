package com.slashrails.run;

import com.slashrails.core.Dir;
import com.slashrails.core.RailNode;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Walks the connected rails around a clicked rail. The walk follows rail exits, up and down
 * ascending rails the way vanilla connects them, and stops at a dead end, a rail that doesn't
 * connect back, an ascending rail when slope smoothing is off, a rail that already belongs to
 * another smoothed run, an unloaded chunk, or the length cap.
 */
public final class RunDetector {

    public enum Failure {
        NOT_A_RAIL, SLOPED, TOO_SHORT, NOTHING_TO_SMOOTH
    }

    /** Either a run or the reason there isn't one. */
    public record Result(List<RailNode> nodes, boolean closed, boolean truncated, Failure failure) {
        public boolean ok() {
            return failure == null;
        }
    }

    private RunDetector() {
    }

    /**
     * @param slopes whether runs may include ascending rails (the server's {@code smoothSlopes});
     *               when false the walk stops at them and clicking one fails with {@link Failure#SLOPED}
     */
    public static Result detect(Level level, BlockPos start, int maxRails, Predicate<BlockPos> taken, boolean slopes) {
        RailNode first = RailGeometry.node(level, start);
        if (first == null) return fail(Failure.NOT_A_RAIL);
        if (first.ascending() && !slopes) return fail(Failure.SLOPED);

        Set<BlockPos> visited = new HashSet<>();
        visited.add(start);
        List<RailNode> forward = new ArrayList<>();
        Walk f = walk(level, first, first, first.b(), maxRails - 1, visited, taken, slopes, forward);
        List<RailNode> order = new ArrayList<>();
        boolean closed = f == Walk.CLOSED;
        boolean truncated = f == Walk.CAPPED;
        if (closed) {
            order.add(first);
            order.addAll(forward);
        } else {
            List<RailNode> backward = new ArrayList<>();
            Walk b = walk(level, first, first, first.a(), maxRails - 1 - forward.size(), visited, taken, slopes, backward);
            truncated |= b == Walk.CAPPED;
            Collections.reverse(backward);
            order.addAll(backward);
            order.add(first);
            order.addAll(forward);
        }

        if (order.size() < (closed ? 4 : 3)) return fail(Failure.TOO_SHORT);
        boolean corner = order.stream().anyMatch(RailNode::isCorner);
        boolean gradeChange = order.stream().anyMatch(RailNode::ascending)
                && order.stream().anyMatch(n -> !n.ascending());
        if (!corner && !gradeChange) return fail(Failure.NOTHING_TO_SMOOTH);
        return new Result(List.copyOf(order), closed, truncated, null);
    }

    private enum Walk { END, CLOSED, CAPPED }

    private static Walk walk(Level level, RailNode origin, RailNode from, Dir out, int budget, Set<BlockPos> visited,
                             Predicate<BlockPos> taken, boolean slopes, List<RailNode> into) {
        RailNode cur = from;
        Dir dir = out;
        while (true) {
            Link link = link(level, cur, dir);
            if (link.unloaded) return Walk.END;
            RailNode next = link.node;
            if (next == null) return Walk.END;
            BlockPos pos = RailGeometry.pos(next);
            if (next.equals(origin)) {
                return into.size() >= 3 ? Walk.CLOSED : Walk.END;
            }
            if (visited.contains(pos)) return Walk.END;
            if (into.size() >= budget) return Walk.CAPPED;
            if (taken.test(pos)) return Walk.END;
            if (next.ascending() && !slopes) return Walk.END;
            visited.add(pos);
            into.add(next);
            cur = next;
            dir = next.otherExit(dir.opposite());
        }
    }

    private record Link(RailNode node, boolean unloaded) {
    }

    private static final Link NONE = new Link(null, false);
    private static final Link UNLOADED = new Link(null, true);

    /**
     * The rail {@code cur} connects to through exit {@code d}, the way vanilla links them: the
     * neighbour sits one block higher past an ascending rail's high exit, and one block lower when
     * it is itself an ascending rail rising back towards {@code cur}. Its exit must lead back.
     */
    private static Link link(Level level, RailNode cur, Dir d) {
        int up = cur.rise() == d ? 1 : 0;
        Dir back = d.opposite();
        BlockPos level0 = new BlockPos(cur.x() + d.dx, cur.y() + up, cur.z() + d.dz);
        if (!level.isLoaded(level0)) return UNLOADED;
        RailNode same = RailGeometry.node(level, level0);
        if (same != null && same.hasExit(back) && same.rise() != back) return new Link(same, false);
        BlockPos below = level0.below();
        RailNode low = RailGeometry.node(level, below);
        if (low != null && low.hasExit(back) && low.rise() == back) return new Link(low, false);
        return NONE;
    }

    private static Result fail(Failure f) {
        return new Result(List.of(), false, false, f);
    }
}
