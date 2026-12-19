package com.slashrails.net;

import com.slashrails.SlashRails;
import com.slashrails.run.SmoothRun;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/**
 * Server -> client: smoothed runs in the player's current dimension. {@code replace} means "this is
 * the full set" (join, dimension change); otherwise the runs are additions. {@code slopes} is the
 * server's {@code smoothSlopes}, so the client's tool preview matches what the server will smooth. (MC 1.20.1: a plain
 * message on its own channel; see {@link RunWire}.)
 */
public record RunsPayload(boolean replace, boolean slopes, List<SmoothRun> runs) {

    public static final ResourceLocation ID = SlashRails.id("runs2");
}
