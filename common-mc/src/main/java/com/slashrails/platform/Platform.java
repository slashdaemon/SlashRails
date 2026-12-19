package com.slashrails.platform;

import net.minecraft.core.BlockPos;
import com.slashrails.net.RemoveRunPayload;
import com.slashrails.net.RunsPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;

import java.nio.file.Path;

/** The few things the shared code needs from the mod loader. Set once by the loader entrypoint. */
public interface Platform {

    void sendRuns(ServerPlayer player, RunsPayload payload);

    void sendRemove(ServerPlayer player, RemoveRunPayload payload);

    /** Whether the player's client has SlashRails (it is required on both sides). */
    boolean clientHasMod(ServerPlayer player);

    /** The cart's max speed on rails, in blocks per tick (NeoForge lets rails and carts change it). */
    double maxRailSpeed(AbstractMinecart cart);

    /** Loader hook fired as a cart passes over a rail (NeoForge {@code onMinecartPass}; no-op on Fabric). */
    void onMinecartPass(BlockState rail, Level level, BlockPos pos, AbstractMinecart cart);

    /**
     * The shape of the rail block {@code state} as the loader's cart physics read it. Fabric: the
     * shape property. Forge and NeoForge: {@code getRailDirection}, which modded rails may override.
     */
    default RailShape railShape(BlockState state, BlockGetter level, BlockPos pos) {
        return state.getValue(((BaseRailBlock) state.getBlock()).getShapeProperty());
    }

    /**
     * Vanilla's per-tick slide toward the low end of a slope, before the x0.2 in water. Forge and
     * NeoForge 21.1 and older let a cart change it ({@code getSlopeAdjustment}); elsewhere it is 1/128.
     */
    default double slopeSlide(AbstractMinecart cart) {
        return 0.0078125;
    }

    /** Whether this build can serve clients without SlashRails (server-only builds, via Polymer). */
    default boolean supportsVanillaClients() {
        return false;
    }

    /** A cart on a smoothed run was moved along its curve this tick (server). */
    default void onCurveStep(AbstractMinecart cart) {
    }

    /** Activator rails share {@code PoweredRailBlock} with powered rails (NeoForge lets mods add more). */
    boolean isActivatorRail(BlockState rail);

    Path configDir();

    Holder HOLDER = new Holder();

    static Platform get() {
        return HOLDER.platform;
    }

    static void set(Platform platform) {
        HOLDER.platform = platform;
    }

    final class Holder {
        private Platform platform;

        private Holder() {
        }
    }
}
