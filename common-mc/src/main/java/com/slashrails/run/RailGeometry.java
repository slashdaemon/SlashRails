package com.slashrails.run;

import com.slashrails.core.Dir;
import com.slashrails.core.RailNode;
import com.slashrails.platform.Platform;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** Translates vanilla rail block states into the core's exit model. */
public final class RailGeometry {

    private RailGeometry() {
    }

    public static boolean isRail(BlockState state) {
        return state.getBlock() instanceof BaseRailBlock;
    }

    /**
     * The rail's shape as the loader's cart physics read it (Forge and NeoForge let a rail block
     * report a shape other than its property), or {@code null} if the block is not a rail.
     */
    @Nullable
    public static RailShape shape(BlockGetter level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof BaseRailBlock)) return null;
        return Platform.get().railShape(state, level, pos);
    }

    /** The two exits of a shape; for an ascending shape the high exit comes first. */
    public static Dir[] exits(RailShape shape) {
        return switch (shape) {
            case NORTH_SOUTH -> new Dir[]{Dir.NORTH, Dir.SOUTH};
            case EAST_WEST -> new Dir[]{Dir.EAST, Dir.WEST};
            case SOUTH_EAST -> new Dir[]{Dir.SOUTH, Dir.EAST};
            case SOUTH_WEST -> new Dir[]{Dir.SOUTH, Dir.WEST};
            case NORTH_WEST -> new Dir[]{Dir.NORTH, Dir.WEST};
            case NORTH_EAST -> new Dir[]{Dir.NORTH, Dir.EAST};
            case ASCENDING_EAST -> new Dir[]{Dir.EAST, Dir.WEST};
            case ASCENDING_WEST -> new Dir[]{Dir.WEST, Dir.EAST};
            case ASCENDING_NORTH -> new Dir[]{Dir.NORTH, Dir.SOUTH};
            case ASCENDING_SOUTH -> new Dir[]{Dir.SOUTH, Dir.NORTH};
        };
    }

    /** The exit on the high side of an ascending shape, or {@code null} for a flat one. */
    @Nullable
    public static Dir rise(RailShape shape) {
        return switch (shape) {
            case ASCENDING_EAST -> Dir.EAST;
            case ASCENDING_WEST -> Dir.WEST;
            case ASCENDING_NORTH -> Dir.NORTH;
            case ASCENDING_SOUTH -> Dir.SOUTH;
            default -> null;
        };
    }

    /** The core node for a rail of {@code shape} at {@code pos}. */
    public static RailNode node(BlockPos pos, RailShape shape) {
        Dir[] ex = exits(shape);
        return new RailNode(pos.getX(), pos.getY(), pos.getZ(), ex[0], ex[1], rise(shape));
    }

    /** The core node for the rail at {@code pos}, or {@code null} if there is no rail there. */
    @Nullable
    public static RailNode node(BlockGetter level, BlockPos pos) {
        RailShape shape = shape(level, pos, level.getBlockState(pos));
        return shape == null ? null : node(pos, shape);
    }

    public static BlockPos step(BlockPos pos, Dir d) {
        return pos.offset(d.dx, 0, d.dz);
    }

    /** Core rail nodes for an ordered list of rail positions. */
    public static List<RailNode> nodes(BlockGetter level, List<BlockPos> rails) {
        return rails.stream().map(p -> {
            RailNode n = node(level, p);
            if (n == null) throw new IllegalStateException("not a rail at " + p);
            return n;
        }).toList();
    }

    /** Whether the block at {@code pos} is still a rail with {@code node}'s exits and rise. */
    public static boolean matches(BlockGetter level, BlockPos pos, BlockState state, RailNode node) {
        RailShape shape = shape(level, pos, state);
        if (shape == null) return false;
        Dir[] ex = exits(shape);
        return node.hasExit(ex[0]) && node.hasExit(ex[1]) && node.rise() == rise(shape);
    }

    public static BlockPos pos(RailNode node) {
        return new BlockPos(node.x(), node.y(), node.z());
    }
}
