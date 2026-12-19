package com.slashrails.run;

import com.slashrails.core.CurveFitter;
import com.slashrails.core.Dir;
import com.slashrails.core.RailNode;
import com.slashrails.core.SmoothCurve;
import net.minecraft.core.BlockPos;

import java.util.List;

/** One smoothed rail run: its rails in travel order and the curve fitted over them. */
public final class SmoothRun {

    private final int id;
    private final List<RailNode> nodes;
    private final boolean closed;
    private final BlockPos[] positions;
    private final boolean[] tight;
    private final boolean[] lowHeadroom;
    private volatile SmoothCurve curve;

    /**
     * @param tight       per rail: no room beside the track, so the curve keeps to the vanilla line there
     * @param lowHeadroom per rail: a block just above the cart, so the curve may rise less there
     */
    public SmoothRun(int id, List<RailNode> nodes, boolean closed, boolean[] tight, boolean[] lowHeadroom) {
        if (tight.length != nodes.size()) throw new IllegalArgumentException("tight[] length");
        if (lowHeadroom.length != nodes.size()) throw new IllegalArgumentException("lowHeadroom[] length");
        this.lowHeadroom = lowHeadroom.clone();
        this.id = id;
        this.nodes = List.copyOf(nodes);
        this.closed = closed;
        this.tight = tight.clone();
        this.positions = nodes.stream().map(RailGeometry::pos).toArray(BlockPos[]::new);
    }

    public int id() {
        return id;
    }

    public List<RailNode> nodes() {
        return nodes;
    }

    public boolean closed() {
        return closed;
    }

    public int size() {
        return positions.length;
    }

    public boolean tight(int index) {
        return tight[index];
    }

    public boolean lowHeadroom(int index) {
        return lowHeadroom[index];
    }

    /** Whether any rail of the run is an ascending rail. */
    public boolean sloped() {
        for (RailNode r : nodes) if (r.ascending()) return true;
        return false;
    }

    /**
     * One byte per rail, shared by the wire format and saves: exits {@code a*4 + b}, 16 tight,
     * 32 ascending, 64 the rise is exit b (else a), 128 low headroom. Read it with {@code & 0xFF}.
     */
    public int railByte(int i) {
        RailNode n = nodes.get(i);
        int v = n.a().ordinal() * 4 + n.b().ordinal();
        if (tight[i]) v |= 16;
        if (n.ascending()) v |= n.rise() == n.b() ? 32 | 64 : 32;
        if (lowHeadroom[i]) v |= 128;
        return v;
    }

    /** The rail node a {@link #railByte} describes at {@code pos}. */
    public static RailNode node(BlockPos pos, int railByte) {
        Dir[] dirs = Dir.values();
        Dir a = dirs[(railByte >> 2) & 3];
        Dir b = dirs[railByte & 3];
        Dir rise = (railByte & 32) == 0 ? null : (railByte & 64) != 0 ? b : a;
        return new RailNode(pos.getX(), pos.getY(), pos.getZ(), a, b, rise);
    }

    public int tightCount() {
        int c = 0;
        for (boolean t : tight) if (t) c++;
        return c;
    }

    public BlockPos rail(int index) {
        return positions[index];
    }

    /** Fitted lazily; identical on server and client because the fit is deterministic. */
    public SmoothCurve curve() {
        SmoothCurve c = curve;
        if (c == null) {
            synchronized (this) {
                c = curve;
                if (c == null) {
                    c = CurveFitter.fit(nodes, closed, tight, lowHeadroom);
                    curve = c;
                }
            }
        }
        return c;
    }
}
