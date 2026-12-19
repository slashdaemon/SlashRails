package com.slashrails.client;

import com.slashrails.SlashRails;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/**
 * Dev-only scripted screenshot run, enabled with {@code -Dslashrails.visualtest=true} and a world
 * opened by quick play. Builds fixtures, moves the camera to fixed viewpoints and saves screenshots
 * to {@code screenshots/slashrails-*.png}, then quits. Does nothing unless the property is set.
 */
public final class VisualTest {

    private static final boolean ENABLED = Boolean.getBoolean("slashrails.visualtest");
    /** Multiplayer mode: join a dedicated server, log the synced run count, snapshot on changes. */
    private static final boolean MP = Boolean.getBoolean("slashrails.mptest");
    private static int lastRuns = -1;
    private static int shotIn = -1;
    private static int shots;

    private record Step(int delay, Runnable action) {
    }

    private static final List<Step> STEPS = new ArrayList<>();
    private static int index;
    private static int wait = -1;

    /** Store-gallery demo takes (common-mc/src/devtools), present on the primary band only. */
    private static final java.util.function.Consumer<Minecraft> DEMO = demoHook();

    private VisualTest() {
    }

    private static java.util.function.Consumer<Minecraft> demoHook() {
        try {
            java.lang.invoke.MethodHandle tick = java.lang.invoke.MethodHandles.publicLookup().findStatic(
                    Class.forName("com.slashrails.client.demo.DemoScenes"), "tick",
                    java.lang.invoke.MethodType.methodType(void.class, Minecraft.class));
            return mc -> {
                try {
                    tick.invoke(mc);
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
            };
        } catch (ReflectiveOperationException e) {
            return mc -> {
            };
        }
    }

    /** Client tick (end). */
    public static void tick(Minecraft mc) {
        DEMO.accept(mc);
        if (MP) {
            mpTick(mc);
            return;
        }
        if (!ENABLED || mc.player == null || mc.getSingleplayerServer() == null) return;
        // An unfocused window pauses singleplayer; keep the script running.
        mc.options.pauseOnLostFocus = false;
        if (mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen) mc.setScreen(null);
        if (wait < 0) {
            build();
            wait = 100; // let the world settle
            return;
        }
        if (--wait > 0) return;
        if (index >= STEPS.size()) return;
        Step s = STEPS.get(index++);
        try {
            s.action().run();
        } catch (RuntimeException e) {
            SlashRails.LOG.error("[visualtest] step {} failed", index, e);
        }
        wait = index < STEPS.size() ? STEPS.get(index).delay() : 1;
    }

    private static void mpTick(Minecraft mc) {
        if (mc.player == null) return;
        mc.options.pauseOnLostFocus = false;
        mc.options.hideGui = true;
        int runs = ClientRuns.all().size();
        if (runs != lastRuns) {
            StringBuilder ids = new StringBuilder();
            for (var r : ClientRuns.all()) ids.append(' ').append(r.id()).append(':').append(r.size());
            SlashRails.LOG.info("[mptest] runs={} ids={}", runs, ids.toString().trim());
            lastRuns = runs;
            shotIn = 60;
        }
        if (shotIn > 0 && --shotIn == 0) {
            String name = "slashrails-mp-" + (shots++) + ".png";
            Shots.grab(mc, name, "mptest");
        }
    }

    private static void build() {
        Minecraft mc = Minecraft.getInstance();
        STEPS.clear();
        cmd(1, "gamerule doDaylightCycle false", "time set 6000", "weather clear", "gamemode creative",
                "gamerule doMobSpawning false");
        // Vanilla staircase (A), the same smoothed (B), a smoothed arc (C), a smoothed loop (D).
        cmd(20, "execute positioned 7 -60 10 run slashrails testtrack staircase 3",
                "execute positioned 7 -60 40 run slashrails testtrack staircase 3 smooth",
                "execute positioned 7 -60 80 run slashrails testtrack arc 12 smooth",
                "execute positioned 67 -60 40 run slashrails testtrack loop 8 smooth",
                "kill @e[type=minecart]");
        step(10, () -> {
            mc.options.hideGui = true;
            mc.options.setCameraType(CameraType.FIRST_PERSON);
        });
        cmd(1, "gamemode spectator");
        view(60, "a-vanilla-topdown", 30, -38, 8, 0, 90);
        view(60, "b-smoothed-topdown", 30, -38, 38, 0, 90);
        view(60, "b-smoothed-angled", 22, -54, 50, 200, 35);
        view(60, "b-smoothed-closeup", 26, -56.5, 40, 180, 60);
        view(60, "a-vanilla-closeup", 26, -56.5, 10, 180, 60);
        view(60, "c-arc-topdown", 20, -34, 72, 0, 90);
        view(60, "d-loop-topdown", 75, -40, 32, 0, 90);
        // Ride the smoothed staircase in third person.
        cmd(20, "gamemode creative", "tp @s 11.5 -59.9 40.5", "summon minecart 11.5 -59.9 40.5 {Motion:[0.4d,0d,0d]}");
        cmd(2, "ride @s mount @e[type=minecart,sort=nearest,limit=1]");
        step(2, () -> mc.options.setCameraType(CameraType.THIRD_PERSON_BACK));
        shot(40, "e-ride-1");
        shot(12, "e-ride-2");
        shot(12, "e-ride-3");
        cmd(20, "ride @s dismount", "kill @e[type=minecart]", "gamemode creative");
        step(2, () -> mc.options.setCameraType(CameraType.FIRST_PERSON));
        // Slopes: a vanilla hill (G), the same smoothed (H), a smoothed valley (I). Rails run east from
        // x 10; the hill's ramps climb at x 18-20 and descend at x 25-27, the top at y -57.
        cmd(20, "execute positioned 7 -60 120 run slashrails testtrack hill 3",
                "execute positioned 7 -60 140 run slashrails testtrack hill 3 smooth",
                "execute positioned 7 -60 160 run slashrails testtrack valley 3 smooth",
                "kill @e[type=minecart]", "gamemode spectator");
        view(60, "g-hill-vanilla-side", 23, -57, 128, 180, 8);
        view(60, "h-hill-smoothed-side", 23, -57, 148, 180, 8);
        view(60, "h-crest-closeup", 18.5, -55, 143.5, 150, 35);
        view(60, "i-valley-smoothed", 23, -53, 167, 180, 40);
        // Ride the smoothed hill in third person.
        cmd(20, "gamemode creative", "tp @s 11.5 -59.9 140.5",
                "summon minecart 11.5 -59.9 140.5 {Motion:[0.4d,0d,0d]}");
        cmd(2, "ride @s mount @e[type=minecart,sort=nearest,limit=1]");
        step(2, () -> mc.options.setCameraType(CameraType.THIRD_PERSON_BACK));
        shot(24, "j-ride-hill-1");
        shot(8, "j-ride-hill-2");
        shot(8, "j-ride-hill-3");
        cmd(20, "ride @s dismount", "kill @e[type=minecart]", "gamemode creative");
        step(2, () -> mc.options.setCameraType(CameraType.FIRST_PERSON));
        // Ramps inside plan curves: a diagonal climb (rails from x 10, z 190, climbing north-east to
        // y -56) and a two-lap helix down (built 5 higher, from y -55; laps over x 12-24, z 218-230).
        cmd(20, "execute positioned 7 -60 190 run slashrails testtrack climb 4 smooth",
                "execute positioned 7 -60 230 run slashrails testtrack helix 2 smooth",
                "kill @e[type=minecart]", "gamemode spectator");
        view(60, "l-climb-smoothed", 20, -50, 199, 180, 40);
        view(60, "m-helix-smoothed", 18, -42, 240, 180, 45);
        cmd(20, "gamemode creative", "tp @s 11.5 -54.9 230.5",
                "summon minecart 11.5 -54.9 230.5 {Motion:[0.4d,0d,0d]}");
        cmd(2, "ride @s mount @e[type=minecart,sort=nearest,limit=1]");
        step(2, () -> mc.options.setCameraType(CameraType.THIRD_PERSON_BACK));
        shot(40, "n-ride-helix-1");
        shot(30, "n-ride-helix-2");
        cmd(20, "ride @s dismount", "kill @e[type=minecart]", "gamemode creative");
        step(2, () -> mc.options.setCameraType(CameraType.FIRST_PERSON));
        // Tool preview: hold the Track Smoother and look at a vanilla rail of A.
        cmd(10, "give @s slashrails:track_smoother", "item replace entity @s weapon.mainhand with slashrails:track_smoother");
        // Eye 1.62 above the feet; aim at the rail at (14, -60, 10) on the straight approach.
        view(10, "f-tool-preview", 11.5, -57.5, 10.5, -90, 58);
        // ...and at the vanilla hill's ramp (G): the preview follows the run over the hill.
        // Eye at y -55.88, x 16.5: pitch 42 meets the middle ramp rail (19, -59) inside its half-block
        // hitbox about 4 blocks away (further is out of reach and targets nothing).
        view(10, "k-tool-preview-ramp", 16.5, -57.5, 120.5, -90, 42);
        step(40, mc::stop);
    }

    private static void view(int delay, String name, double x, double y, double z, float yaw, float pitch) {
        cmd(delay, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f %.1f %.1f", x, y, z, yaw, pitch));
        fly(2);
        shot(40, name);
    }

    /** Hover where teleported instead of falling (creative flight, both sides). */
    private static void fly(int delay) {
        step(delay, () -> {
            Minecraft mc = Minecraft.getInstance();
            mc.player.getAbilities().flying = true;
            MinecraftServer server = mc.getSingleplayerServer();
            java.util.UUID id = mc.player.getUUID();
            server.execute(() -> {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null) {
                    p.getAbilities().flying = true;
                    p.onUpdateAbilities();
                }
            });
        });
    }

    private static void shot(int delay, String name) {
        step(delay, () -> {
            Minecraft mc = Minecraft.getInstance();
            Shots.grab(mc, "slashrails-" + name + ".png", "visualtest");
        });
    }

    private static void cmd(int delay, String... commands) {
        step(delay, () -> {
            Minecraft mc = Minecraft.getInstance();
            MinecraftServer server = mc.getSingleplayerServer();
            java.util.UUID id = mc.player.getUUID();
            server.execute(() -> {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p == null) return;
                for (String c : commands) {
                    server.getCommands().performPrefixedCommand(com.slashrails.Perms.asAdmin(p.createCommandSourceStack()), c);
                }
            });
        });
    }

    private static void step(int delay, Runnable r) {
        STEPS.add(new Step(delay, r));
    }
}
