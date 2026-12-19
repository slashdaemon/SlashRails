package com.slashrails.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.slashrails.core.RailNode;
import com.slashrails.run.RunService;
import com.slashrails.run.SmoothRunRegistry;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.vehicle.AbstractMinecart;

import java.util.List;

/**
 * {@code /slashrails} — operator tools for testing:
 * <ul>
 *   <li>{@code testtrack <kind> [size] [smooth]} builds a repeatable fixture next to you, with a
 *       powered rail and a detector rail (lamp beside it) on the straights, and a cart at the start.</li>
 *   <li>{@code probe [ticks]} measures the ride of the cart you're in: max heading change per tick.</li>
 *   <li>{@code selftest} rides every fixture vanilla and smoothed, unattended, and reports pass/fail.</li>
 *   <li>{@code list} counts smoothed runs in this dimension.</li>
 * </ul>
 */
public final class SlashRailsCommand {

    private SlashRailsCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> testtrack = Commands.literal("testtrack");
        sized(testtrack, "staircase", 1, 16, 4, n -> TestTracks.flat(TestTracks.staircase(n, 6)), false);
        sized(testtrack, "arc", 4, 64, 16, n -> TestTracks.flat(TestTracks.arc(n)), false);
        sized(testtrack, "scurve", 4, 32, 10, n -> TestTracks.flat(TestTracks.sCurve(n)), false);
        sized(testtrack, "loop", 4, 48, 10, n -> TestTracks.flat(TestTracks.loop(n)), true);
        sized(testtrack, "diagonal", 2, 32, 10, n -> TestTracks.flat(TestTracks.diagonal(n)), false);
        // size = the height of the ramps (3 blocks by default), with a 4-rail top or bottom
        sized(testtrack, "hill", 1, 16, 3, n -> TestTracks.hill(n, 4), false);
        sized(testtrack, "valley", 1, 3, 3, n -> TestTracks.valley(n, 4), false);
        // climb: size = blocks climbed (a ramp per step of a north-east staircase); helix: laps
        // down (4 blocks each, radius-4 arcs); rampcurve: an S-curve of radius size with a ramp
        sized(testtrack, "climb", 1, 16, 4, TestTracks::diagonalClimb, false);
        sized(testtrack, "helix", 1, 4, 2, n -> TestTracks.helixDown(4, n), false);
        sized(testtrack, "rampcurve", 4, 32, 10, TestTracks::sCurveRamp, false);
        List<TestTracks.Step> corner = TestTracks.flat(TestTracks.corner());
        testtrack.then(Commands.literal("corner")
                .executes(c -> build(c, corner, false, false))
                .then(Commands.literal("smooth").executes(c -> build(c, corner, false, true))));

        dispatcher.register(Commands.literal("slashrails")
                .requires(com.slashrails.Perms::isGamemaster)
                .then(testtrack)
                .then(Commands.literal("probe")
                        .executes(c -> probe(c, 200))
                        .then(Commands.argument("ticks", IntegerArgumentType.integer(20, 6000))
                                .executes(c -> probe(c, IntegerArgumentType.getInteger(c, "ticks")))))
                .then(Commands.literal("selftest").executes(SlashRailsCommand::selftest))
                .then(Commands.literal("list").executes(SlashRailsCommand::list)));
    }

    private interface Walk {
        List<TestTracks.Step> make(int size);
    }

    private static void sized(LiteralArgumentBuilder<CommandSourceStack> parent, String name, int min, int max,
                              int def, Walk walk, boolean closed) {
        parent.then(Commands.literal(name)
                .executes(c -> build(c, walk.make(def), closed, false))
                .then(Commands.argument("size", IntegerArgumentType.integer(min, max))
                        .executes(c -> build(c, walk.make(IntegerArgumentType.getInteger(c, "size")), closed, false))
                        .then(Commands.literal("smooth")
                                .executes(c -> build(c, walk.make(IntegerArgumentType.getInteger(c, "size")), closed, true)))));
    }

    private static int build(CommandContext<CommandSourceStack> c, List<TestTracks.Step> steps, boolean closed,
                             boolean smooth) {
        CommandSourceStack src = c.getSource();
        ServerLevel level = src.getLevel();
        BlockPos origin = BlockPos.containing(src.getPosition()).offset(3, 0, 0);
        TrackBuilder.Fixture f = TrackBuilder.build3(level, origin, steps, closed, TrackBuilder.Options.NONE);

        RailNode first = f.nodes().get(closed ? 0 : 1);
        level.addFreshEntity(com.slashrails.ride.Carts.create(level, first.x() + 0.5, first.y() + 0.0625, first.z() + 0.5, com.slashrails.ride.CartKind.RIDDEN));

        int rails = f.nodes().size();
        if (smooth) {
            Component result = RunService.smooth(level, new BlockPos(first.x(), first.y(), first.z()));
            src.sendSuccess(() -> Component.literal("Built " + rails + " rails. ").append(result), false);
        } else {
            src.sendSuccess(() -> Component.literal("Built " + rails
                    + " rails (vanilla). Use the Track Smoother on them to smooth."), false);
        }
        return rails;
    }

    private static int probe(CommandContext<CommandSourceStack> c, int ticks) {
        ServerPlayer player = c.getSource().getPlayer();
        if (player == null || !(player.getVehicle() instanceof AbstractMinecart)) {
            c.getSource().sendFailure(Component.literal("Ride a minecart first, then run /slashrails probe."));
            return 0;
        }
        RideProbe.start(player, ticks);
        c.getSource().sendSuccess(() -> Component.literal("Probing the ride for " + ticks + " ticks..."), false);
        return 1;
    }

    private static int selftest(CommandContext<CommandSourceStack> c) {
        if (!SelfTest.start(c.getSource())) {
            c.getSource().sendFailure(Component.literal("A self-test is already running."));
            return 0;
        }
        c.getSource().sendSuccess(() -> Component.literal("SlashRails self-test started."), true);
        return 1;
    }

    private static int list(CommandContext<CommandSourceStack> c) {
        SmoothRunRegistry registry = SmoothRunRegistry.get(c.getSource().getLevel());
        int rails = registry.all().stream().mapToInt(r -> r.size()).sum();
        int runs = registry.all().size();
        c.getSource().sendSuccess(() -> Component.literal(runs + " smoothed runs, " + rails + " rails in this dimension."), false);
        return runs;
    }
}
