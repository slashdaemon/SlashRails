package com.slashrails.neoforge;

import com.slashrails.net.RemoveRunPayload;
import com.slashrails.net.RunsPayload;
import com.slashrails.platform.Platform;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;

import java.nio.file.Path;

final class NeoForgePlatform implements Platform {

    @Override
    public void sendRuns(ServerPlayer player, RunsPayload payload) {
        PacketDistributor.sendToPlayer(player, payload);
    }

    @Override
    public void sendRemove(ServerPlayer player, RemoveRunPayload payload) {
        PacketDistributor.sendToPlayer(player, payload);
    }

    @Override
    public boolean clientHasMod(ServerPlayer player) {
        return player.connection.hasChannel(RunsPayload.TYPE);
    }

    @Override
    public double maxRailSpeed(AbstractMinecart cart) {
        return NeoForgeCarts.maxRailSpeed(cart);
    }

    @Override
    public void onMinecartPass(BlockState rail, Level level, BlockPos pos, AbstractMinecart cart) {
        NeoForgeCarts.onMinecartPass(rail, level, pos, cart);
    }

    @Override
    public boolean isActivatorRail(BlockState rail) {
        return rail.getBlock() instanceof PoweredRailBlock p && p.isActivatorRail();
    }

    @Override
    public RailShape railShape(BlockState state, BlockGetter level, BlockPos pos) {
        return ((BaseRailBlock) state.getBlock()).getRailDirection(state, level, pos, null);
    }

    @Override
    public double slopeSlide(AbstractMinecart cart) {
        return NeoForgeCarts.slopeSlide(cart);
    }

    @Override
    public Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }
}
