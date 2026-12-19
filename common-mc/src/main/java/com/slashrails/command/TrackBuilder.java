package com.slashrails.command;

import com.slashrails.core.Dir;
import com.slashrails.core.RailNode;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DetectorRailBlock;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.RailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Lays test tracks: a floor, the rails in their exact shapes, a powered rail and a detector + lamp. */
final class TrackBuilder {

    /** What was built. {@code lamp} is next to the detector rail (null on loops). */
    record Fixture(List<RailNode> nodes, boolean closed, @Nullable BlockPos lamp, Dir startDir, int minX, int minZ,
                   int maxX, int maxZ, int y, @Nullable BlockPos rampStart, int minY, int maxY) {

        /** Clear the fixture's area (and {@code margin} blocks around it in plan). */
        void clear(ServerLevel level, int margin) {
            TrackBuilder.clear(level, minX - margin, minZ - margin, maxX + margin, maxZ + margin, minY, maxY);
        }
    }

    /**
     * @param trench         wall in the middle third of the track on both sides (a 1-wide cutting)
     * @param ramp           lead in with vanilla rails one block lower and an ascending rail up to the
     *                       first rail (with slope smoothing off the run stops at the slope, so a cart
     *                       crosses from vanilla onto the curve)
     * @param noPower        no powered rail near the start
     * @param boostRamp      every ascending rail is a powered rail on a redstone block
     * @param detectorOnRamp the detector rail is the middle ascending rail instead of near the end
     * @param ceiling        a 1-high tunnel: each rail's roof a block over the highest rail top (a
     *                       ramp's high end) among it and its two neighbours
     * @param loopBoost      a closed loop gets a powered rail on its second rail
     */
    record Options(boolean trench, boolean ramp, boolean noPower, boolean boostRamp, boolean detectorOnRamp,
                   boolean ceiling, boolean loopBoost) {
        static final Options NONE = new Options(false, false, false, false, false, false, false);
    }

    private TrackBuilder() {
    }

    static Fixture build(ServerLevel level, BlockPos origin, List<Dir> steps, boolean closed) {
        return build3(level, origin, TestTracks.flat(steps), closed, Options.NONE);
    }

    static Fixture build3(ServerLevel level, BlockPos origin, List<TestTracks.Step> steps, boolean closed,
                          Options o) {
        boolean trench = o.trench(), ramp = o.ramp();
        // A walk deeper than a valley's three blocks (a helix going down) starts higher, so it never
        // reaches bedrock in a superflat world.
        int dip = TestTracks.dip(steps);
        if (dip > 3) origin = origin.above(dip - 3);
        List<RailNode> nodes = closed ? closedNodes(origin, steps) : openNodes(origin, steps);
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (RailNode n : nodes) {
            minX = Math.min(minX, n.x());
            maxX = Math.max(maxX, n.x());
            minZ = Math.min(minZ, n.z());
            maxZ = Math.max(maxZ, n.z());
            minY = Math.min(minY, n.y());
            maxY = Math.max(maxY, n.y());
        }
        int y = origin.getY();
        clear(level, minX - 3, minZ - 3, maxX + 3, maxZ + 3, minY, maxY);

        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        // A pillar under every rail above the floor: rails need a block below, and an ascending rail
        // needs one beside its high end (the next rail's support). A walk that passes over itself (a
        // helix) stands on single blocks instead: a pillar would rise right beside the lap below.
        java.util.Set<Long> columns = new java.util.HashSet<>();
        boolean overlaps = false;
        for (RailNode n : nodes) overlaps |= !columns.add(((long) n.x() << 32) ^ (n.z() & 0xffffffffL));
        for (RailNode n : nodes) {
            int from = overlaps ? n.y() - 1 : minY;
            for (int py = from; py < n.y(); py++) {
                level.setBlock(new BlockPos(n.x(), py, n.z()), Blocks.SMOOTH_STONE.defaultBlockState(), flags);
            }
        }
        int poweredAt = -1, detectorAt = -1;
        if (!closed && nodes.size() >= 16) {
            poweredAt = o.noPower() ? -1 : 3;
            detectorAt = nodes.size() - 4;
        }
        if (closed && o.loopBoost()) poweredAt = 1;
        if (o.detectorOnRamp()) {
            List<Integer> ramps = new ArrayList<>();
            for (int i = 0; i < nodes.size(); i++) if (nodes.get(i).ascending()) ramps.add(i);
            if (!ramps.isEmpty()) detectorAt = ramps.get(ramps.size() / 2);
        }
        BlockPos lamp = null;
        // Two passes: placing a rail re-shapes it from its neighbours; setting the shape on an
        // already-placed rail of the same block does not.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < nodes.size(); i++) {
                RailNode n = nodes.get(i);
                BlockPos p = new BlockPos(n.x(), n.y(), n.z());
                RailShape shape = n.ascending() ? ascending(n.rise()) : shapeOf(n.a(), n.b());
                BlockState state;
                if (o.boostRamp() && n.ascending() && i != detectorAt) {
                    level.setBlock(p.below(), Blocks.REDSTONE_BLOCK.defaultBlockState(), flags);
                    state = Blocks.POWERED_RAIL.defaultBlockState()
                            .setValue(PoweredRailBlock.SHAPE, shape).setValue(PoweredRailBlock.POWERED, true);
                } else if (i == poweredAt) {
                    level.setBlock(p.below(), Blocks.REDSTONE_BLOCK.defaultBlockState(), flags);
                    state = Blocks.POWERED_RAIL.defaultBlockState()
                            .setValue(PoweredRailBlock.SHAPE, shape).setValue(PoweredRailBlock.POWERED, true);
                } else if (i == detectorAt) {
                    state = Blocks.DETECTOR_RAIL.defaultBlockState()
                            .setValue(BaseRailBlock.WATERLOGGED, false).setValue(DetectorRailBlock.SHAPE, shape);
                    Dir side = n.a() == Dir.EAST || n.a() == Dir.WEST ? Dir.NORTH : Dir.EAST;
                    lamp = p.offset(side.dx, 0, side.dz);
                    level.setBlock(lamp, Blocks.REDSTONE_LAMP.defaultBlockState(), Block.UPDATE_ALL);
                } else {
                    state = Blocks.RAIL.defaultBlockState().setValue(RailBlock.SHAPE, shape);
                }
                level.setBlock(p, state, flags);
            }
        }
        if (trench) {
            java.util.Set<BlockPos> railSet = new java.util.HashSet<>();
            for (RailNode n : nodes) railSet.add(new BlockPos(n.x(), n.y(), n.z()));
            for (int i = nodes.size() / 3; i < nodes.size() * 2 / 3; i++) {
                RailNode n = nodes.get(i);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        BlockPos w = new BlockPos(n.x() + dx, n.y(), n.z() + dz);
                        if (railSet.contains(w)) continue;
                        level.setBlock(w, Blocks.STONE_BRICKS.defaultBlockState(), flags);
                        level.setBlock(w.above(), Blocks.STONE_BRICKS.defaultBlockState(), flags);
                    }
                }
            }
        }
        if (o.ceiling()) {
            for (int i = 0; i < nodes.size(); i++) {
                RailNode n = nodes.get(i);
                // A vanilla cart on a ramp moves a block up (at the ramp's high end) and only then
                // drops onto the next rail down, so the roof over a rail must clear its neighbours'
                // tops too.
                int top = Integer.MIN_VALUE;
                for (int k = i - 1; k <= i + 1; k++) {
                    if ((k < 0 || k >= nodes.size()) && !closed) {
                        continue;
                    }
                    RailNode m = nodes.get(Math.floorMod(k, nodes.size()));
                    top = Math.max(top, m.y() + (m.ascending() ? 1 : 0));
                }
                BlockPos roof = new BlockPos(n.x(), top + 1, n.z());
                level.setBlock(roof, Blocks.STONE_BRICKS.defaultBlockState(), flags);
            }
        }
        TestTracks.Step startDir = steps.get(0);
        BlockPos rampStart = null;
        if (ramp && !closed && startDir.dir() == Dir.EAST) {
            RailNode first = nodes.get(0);
            for (int x = first.x() - 8; x <= first.x() - 1; x++) {
                BlockPos lower = new BlockPos(x, y - 1, first.z());
                level.setBlock(lower.below(), Blocks.SMOOTH_STONE.defaultBlockState(), flags);
                RailShape shape = x == first.x() - 1 ? RailShape.ASCENDING_EAST : RailShape.EAST_WEST;
                level.setBlock(lower, Blocks.RAIL.defaultBlockState().setValue(RailBlock.SHAPE, shape), flags);
            }
            rampStart = new BlockPos(first.x() - 7, y - 1, first.z());
        }
        return new Fixture(nodes, closed, lamp, startDir.dir(), minX - (ramp ? 9 : 0), minZ, maxX, maxZ, y, rampStart,
                minY, maxY);
    }

    static void clear(ServerLevel level, int x0, int z0, int x1, int z1, int y) {
        clear(level, x0, z0, x1, z1, y, y);
    }

    /** A smooth-stone floor under {@code y0} and air from {@code y0} to {@code y1 + 3}. */
    static void clear(ServerLevel level, int x0, int z0, int x1, int z1, int y0, int y1) {
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                level.setBlock(new BlockPos(x, y0 - 1, z), Blocks.SMOOTH_STONE.defaultBlockState(), flags);
                for (int yy = y0; yy <= y1 + 3; yy++) {
                    level.setBlock(new BlockPos(x, yy, z), Blocks.AIR.defaultBlockState(), flags);
                }
            }
        }
    }

    /** Rails of an open walk; a step up leaves from an ascending rail, a step down arrives on one. */
    static List<RailNode> openNodes(BlockPos origin, List<TestTracks.Step> steps) {
        int n = steps.size() + 1;
        Dir[] rise = new Dir[n];
        for (int i = 0; i < steps.size(); i++) {
            TestTracks.Step st = steps.get(i);
            if (st.dy() > 0) rise[i] = st.dir();
            if (st.dy() < 0) rise[i + 1] = st.dir().opposite();
        }
        List<RailNode> out = new ArrayList<>(n);
        int x = origin.getX(), y = origin.getY(), z = origin.getZ();
        for (int i = 0; i < n; i++) {
            Dir back = i > 0 ? steps.get(i - 1).dir().opposite() : steps.get(0).dir().opposite();
            Dir fwd = i < n - 1 ? steps.get(i).dir() : steps.get(n - 2).dir();
            out.add(new RailNode(x, y, z, back, fwd, rise[i]));
            if (i < n - 1) {
                x += steps.get(i).dir().dx;
                y += steps.get(i).dy();
                z += steps.get(i).dir().dz;
            }
        }
        return out;
    }

    static List<RailNode> closedNodes(BlockPos origin, List<TestTracks.Step> steps) {
        int n = steps.size();
        Dir[] rise = new Dir[n];
        for (int i = 0; i < n; i++) {
            TestTracks.Step st = steps.get(i);
            if (st.dy() > 0) rise[i] = st.dir();
            if (st.dy() < 0) rise[(i + 1) % n] = st.dir().opposite();
        }
        List<RailNode> out = new ArrayList<>(n);
        int x = origin.getX(), y = origin.getY(), z = origin.getZ();
        for (int i = 0; i < n; i++) {
            Dir fwd = steps.get(i).dir();
            out.add(new RailNode(x, y, z, steps.get((i - 1 + n) % n).dir().opposite(), fwd, rise[i]));
            x += fwd.dx;
            y += steps.get(i).dy();
            z += fwd.dz;
        }
        return out;
    }

    static RailShape ascending(Dir rise) {
        return switch (rise) {
            case EAST -> RailShape.ASCENDING_EAST;
            case WEST -> RailShape.ASCENDING_WEST;
            case NORTH -> RailShape.ASCENDING_NORTH;
            case SOUTH -> RailShape.ASCENDING_SOUTH;
        };
    }

    static RailShape shapeOf(Dir a, Dir b) {
        boolean n = a == Dir.NORTH || b == Dir.NORTH, s = a == Dir.SOUTH || b == Dir.SOUTH;
        boolean e = a == Dir.EAST || b == Dir.EAST, w = a == Dir.WEST || b == Dir.WEST;
        if (n && s) return RailShape.NORTH_SOUTH;
        if (e && w) return RailShape.EAST_WEST;
        if (s && e) return RailShape.SOUTH_EAST;
        if (s && w) return RailShape.SOUTH_WEST;
        if (n && w) return RailShape.NORTH_WEST;
        return RailShape.NORTH_EAST;
    }
}
