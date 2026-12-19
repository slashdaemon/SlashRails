package com.slashrails.core;

import java.util.ArrayList;
import java.util.List;

/** Builds rail runs from grid walks, the way a player would lay them. */
final class Tracks {

    private Tracks() {
    }

    /** An open walk of unit steps from (0,0); the end rails continue straight. */
    static List<RailNode> open(List<Dir> steps) {
        int n = steps.size() + 1;
        int[] xs = new int[n], zs = new int[n];
        for (int i = 0; i < steps.size(); i++) {
            xs[i + 1] = xs[i] + steps.get(i).dx;
            zs[i + 1] = zs[i] + steps.get(i).dz;
        }
        List<RailNode> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Dir back = i > 0 ? steps.get(i - 1).opposite() : null;
            Dir fwd = i < n - 1 ? steps.get(i) : null;
            if (back == null) back = fwd.opposite();
            if (fwd == null) fwd = back.opposite();
            out.add(new RailNode(xs[i], 64, zs[i], back, fwd));
        }
        return out;
    }

    /** A closed walk (must return to the start). */
    static List<RailNode> closed(List<Dir> steps) {
        int n = steps.size();
        List<RailNode> out = new ArrayList<>();
        int x = 0, z = 0;
        for (int i = 0; i < n; i++) {
            Dir back = steps.get((i - 1 + n) % n).opposite();
            Dir fwd = steps.get(i);
            out.add(new RailNode(x, 64, z, back, fwd));
            x += fwd.dx;
            z += fwd.dz;
        }
        if (x != 0 || z != 0) throw new IllegalStateException("walk does not close");
        return out;
    }

    /** One step of a 3D walk: a plan direction and a height change of -1, 0 or +1. */
    record Step(Dir dir, int dy) {
        static Step flat(Dir d) {
            return new Step(d, 0);
        }
    }

    /**
     * An open 3D walk from (0, 64, 0). A step up leaves from an ascending rail (the lower rail of a
     * climb is the one that turns ascending, as in vanilla); a step down arrives on one.
     */
    static List<RailNode> open3(List<Step> steps) {
        int n = steps.size() + 1;
        Dir[] rise = new Dir[n];
        for (int i = 0; i < steps.size(); i++) {
            Step st = steps.get(i);
            if (st.dy() > 0) rise[i] = st.dir();
            if (st.dy() < 0) rise[i + 1] = st.dir().opposite();
        }
        List<RailNode> out = new ArrayList<>();
        int x = 0, y = 64, z = 0;
        for (int i = 0; i < n; i++) {
            Dir back = i > 0 ? steps.get(i - 1).dir().opposite() : null;
            Dir fwd = i < n - 1 ? steps.get(i).dir() : null;
            if (back == null) back = fwd.opposite();
            if (fwd == null) fwd = back.opposite();
            out.add(new RailNode(x, y, z, back, fwd, rise[i]));
            if (i < n - 1) {
                x += steps.get(i).dir().dx;
                y += steps.get(i).dy();
                z += steps.get(i).dir().dz;
            }
        }
        return out;
    }

    /** A closed 3D walk (must return to its start in plan and height). */
    static List<RailNode> closed3(List<Step> steps) {
        int n = steps.size();
        Dir[] rise = new Dir[n];
        for (int i = 0; i < n; i++) {
            Step st = steps.get(i);
            if (st.dy() > 0) rise[i] = st.dir();
            if (st.dy() < 0) rise[(i + 1) % n] = st.dir().opposite();
        }
        List<RailNode> out = new ArrayList<>();
        int x = 0, y = 64, z = 0;
        for (int i = 0; i < n; i++) {
            Dir back = steps.get((i - 1 + n) % n).dir().opposite();
            Dir fwd = steps.get(i).dir();
            out.add(new RailNode(x, y, z, back, fwd, rise[i]));
            x += fwd.dx;
            y += steps.get(i).dy();
            z += fwd.dz;
        }
        if (x != 0 || y != 64 || z != 0) throw new IllegalStateException("walk does not close");
        return out;
    }

    static List<Step> flat(Dir d, int k) {
        List<Step> l = new ArrayList<>();
        for (int i = 0; i < k; i++) l.add(Step.flat(d));
        return l;
    }

    static List<Step> climb(Dir d, int k, int dy) {
        List<Step> l = new ArrayList<>();
        for (int i = 0; i < k; i++) l.add(new Step(d, dy));
        return l;
    }

    @SafeVarargs
    static List<Step> concat(List<Step>... parts) {
        List<Step> l = new ArrayList<>();
        for (List<Step> p : parts) l.addAll(p);
        return l;
    }

    static List<Step> flat(List<Dir> walk) {
        List<Step> l = new ArrayList<>();
        for (Dir d : walk) l.add(Step.flat(d));
        return l;
    }

    /** Flat, a ramp of {@code ramp} up, {@code top} flat, the same ramp down, flat. */
    static List<Step> hill(int ramp, int top) {
        return concat(flat(Dir.EAST, 8), climb(Dir.EAST, ramp, 1), flat(Dir.EAST, top), climb(Dir.EAST, ramp, -1),
                flat(Dir.EAST, 8));
    }

    /**
     * A diagonal climb: a staircase heading north-east (two rails east, one north) whose east steps
     * are ramps, so each step climbs a block (corner, ramp, corner, ...), between east approaches.
     */
    static List<Step> diagonalClimb(int periods) {
        List<Step> l = flat(Dir.EAST, 6);
        for (int i = 0; i < periods; i++) {
            l.add(Step.flat(Dir.EAST));
            l.add(new Step(Dir.EAST, 1));
            l.add(Step.flat(Dir.NORTH));
        }
        l.addAll(flat(Dir.EAST, 6));
        return l;
    }

    /**
     * A helix going down: per lap, four sides of a straight with one ramp down, joined by quarter
     * arcs of radius {@code r}; each lap lies four blocks under the last, over the same columns. The
     * last lap leaves southward after its fourth side instead of turning back east (an exit east would
     * run under the last lap's first side, too close below it).
     */
    static List<Step> helixDown(int r, int laps) {
        List<Dir> q = quarterArc(r);
        Dir[][] rot = {
            {Dir.EAST, Dir.NORTH}, {Dir.NORTH, Dir.WEST}, {Dir.WEST, Dir.SOUTH}, {Dir.SOUTH, Dir.EAST}
        };
        List<Step> l = flat(Dir.EAST, 6);
        for (int lap = 0; lap < laps; lap++) {
            for (int k = 0; k < 4; k++) {
                Dir[] map = rot[k];
                Dir d = map[0];
                l.add(Step.flat(d));
                l.add(new Step(d, -1));
                l.add(Step.flat(d));
                l.add(Step.flat(d));
                if (lap == laps - 1 && k == 3) break;
                for (Dir e : q) l.add(Step.flat(e == Dir.EAST ? map[0] : map[1]));
            }
        }
        l.addAll(flat(Dir.SOUTH, 6));
        return l;
    }

    /** {@link #sCurve} with a ramp up on the straight where its two arcs meet. */
    static List<Step> sCurveRamp(int r) {
        List<Step> l = new ArrayList<>(flat(sCurve(r)));
        int mid = l.size() / 2;
        for (int off = 0; off < l.size(); off++) {
            for (int i : new int[] {mid + off, mid - off}) {
                if (i < 1 || i >= l.size() - 1) continue;
                Dir d = l.get(i).dir();
                if (l.get(i - 1).dir() == d && l.get(i + 1).dir() == d) {
                    l.set(i, new Step(d, 1));
                    return l;
                }
            }
        }
        throw new IllegalStateException("no straight in the S-curve");
    }

    static List<Step> valley(int ramp, int bottom) {
        return concat(flat(Dir.EAST, 8), climb(Dir.EAST, ramp, -1), flat(Dir.EAST, bottom), climb(Dir.EAST, ramp, 1),
                flat(Dir.EAST, 8));
    }

    static List<Dir> repeat(Dir d, int k) {
        List<Dir> l = new ArrayList<>();
        for (int i = 0; i < k; i++) l.add(d);
        return l;
    }

    /** 1:N staircase heading east, stepping north once every N, with straight approaches. */
    static List<Dir> staircase(int n, int stepsCount) {
        List<Dir> l = new ArrayList<>(repeat(Dir.EAST, 6));
        for (int s = 0; s < stepsCount; s++) {
            l.addAll(repeat(Dir.EAST, n));
            l.add(Dir.NORTH);
        }
        l.addAll(repeat(Dir.EAST, 6));
        return l;
    }

    /** Alternating corners heading north-east, with straight approaches. */
    static List<Dir> diagonal(int pairs) {
        List<Dir> l = new ArrayList<>(repeat(Dir.EAST, 4));
        for (int i = 0; i < pairs; i++) {
            l.add(Dir.EAST);
            l.add(Dir.NORTH);
        }
        l.addAll(repeat(Dir.NORTH, 4));
        return l;
    }

    /** 4-connected rasterisation of a quarter circle, from heading east to heading north. */
    static List<Dir> quarterArc(int r) {
        List<Dir> l = new ArrayList<>();
        // Centre at (0, -r); start at (0,0) heading east; end at (r, -r) heading north.
        int x = 0, z = 0;
        while (!(x == r && z == -r)) {
            double ex = err(x + 1, z, r), en = err(x, z - 1, r);
            boolean canE = x < r, canN = z > -r;
            if (canE && (!canN || ex <= en)) {
                l.add(Dir.EAST);
                x++;
            } else {
                l.add(Dir.NORTH);
                z--;
            }
        }
        return l;
    }

    private static double err(int x, int z, int r) {
        double dx = x, dz = z + r;
        return Math.abs(Math.sqrt(dx * dx + dz * dz) - r);
    }

    static List<Dir> withApproaches(List<Dir> body) {
        List<Dir> l = new ArrayList<>(repeat(body.get(0), 5));
        l.addAll(body);
        l.addAll(repeat(body.get(body.size() - 1), 5));
        return l;
    }

    /** A left-turning arc into a right-turning arc. */
    static List<Dir> sCurve(int r) {
        List<Dir> first = quarterArc(r);
        List<Dir> l = new ArrayList<>(first);
        for (Dir d : first) {
            l.add(d == Dir.EAST ? Dir.NORTH : Dir.EAST);
        }
        return withApproaches(l);
    }

    /** Closed rasterised circle made of four quarter arcs. */
    static List<Dir> loop(int r) {
        List<Dir> q = quarterArc(r);
        List<Dir> l = new ArrayList<>();
        Dir[][] rot = {
            {Dir.EAST, Dir.NORTH}, {Dir.NORTH, Dir.WEST}, {Dir.WEST, Dir.SOUTH}, {Dir.SOUTH, Dir.EAST}
        };
        for (Dir[] map : rot) {
            for (Dir d : q) l.add(d == Dir.EAST ? map[0] : map[1]);
        }
        return l;
    }
}
