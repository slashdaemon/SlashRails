package com.slashrails.command;

import com.slashrails.core.Dir;

import java.util.ArrayList;
import java.util.List;

/** Grid walks for the {@code /slashrails testtrack} fixtures (mirrors the core test fixtures). */
final class TestTracks {

    private TestTracks() {
    }

    /** One step of a walk: a direction and a height change (+1 up a ramp, -1 down one, 0 flat). */
    record Step(Dir dir, int dy) {
    }

    static List<Step> flat(List<Dir> walk) {
        List<Step> l = new ArrayList<>(walk.size());
        for (Dir d : walk) l.add(new Step(d, 0));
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

    /** Flat, a ramp {@code ramp} blocks up, {@code top} flat, the same ramp down, flat (heading east). */
    static List<Step> hill(int ramp, int top) {
        return concat(climb(Dir.EAST, 8, 0), climb(Dir.EAST, ramp, 1), climb(Dir.EAST, top, 0),
                climb(Dir.EAST, ramp, -1), climb(Dir.EAST, 8, 0));
    }

    /** Flat, a ramp {@code ramp} blocks down, {@code bottom} flat, the same ramp up, flat (heading east). */
    static List<Step> valley(int ramp, int bottom) {
        return concat(climb(Dir.EAST, 8, 0), climb(Dir.EAST, ramp, -1), climb(Dir.EAST, Math.max(1, bottom), 0),
                climb(Dir.EAST, ramp, 1), climb(Dir.EAST, 8, 0));
    }

    /**
     * A diagonal climb: a staircase heading north-east (two rails east, one north) whose east steps
     * are ramps, so each step climbs a block (corner, ramp, corner, ...), between east approaches.
     */
    static List<Step> diagonalClimb(int periods) {
        List<Step> l = new ArrayList<>(climb(Dir.EAST, 6, 0));
        for (int i = 0; i < periods; i++) {
            l.add(new Step(Dir.EAST, 0));
            l.add(new Step(Dir.EAST, 1));
            l.add(new Step(Dir.NORTH, 0));
        }
        l.addAll(climb(Dir.EAST, 6, 0));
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
        List<Step> l = new ArrayList<>(climb(Dir.EAST, 6, 0));
        for (int lap = 0; lap < laps; lap++) {
            for (int k = 0; k < 4; k++) {
                Dir[] map = rot[k];
                Dir d = map[0];
                l.add(new Step(d, 0));
                l.add(new Step(d, -1));
                l.add(new Step(d, 0));
                l.add(new Step(d, 0));
                if (lap == laps - 1 && k == 3) break;
                for (Dir e : q) l.add(new Step(e == Dir.EAST ? map[0] : map[1], 0));
            }
        }
        l.addAll(climb(Dir.SOUTH, 6, 0));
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

    /** How far below its start a walk goes. */
    static int dip(List<Step> steps) {
        int y = 0, dip = 0;
        for (Step st : steps) {
            y += st.dy();
            dip = Math.max(dip, -y);
        }
        return dip;
    }

    static List<Dir> repeat(Dir d, int k) {
        List<Dir> l = new ArrayList<>();
        for (int i = 0; i < k; i++) l.add(d);
        return l;
    }

    static List<Dir> staircase(int n, int steps) {
        List<Dir> l = new ArrayList<>(repeat(Dir.EAST, 8));
        for (int s = 0; s < steps; s++) {
            l.addAll(repeat(Dir.EAST, n));
            l.add(Dir.NORTH);
        }
        l.addAll(repeat(Dir.EAST, 8));
        return l;
    }

    static List<Dir> diagonal(int pairs) {
        List<Dir> l = new ArrayList<>(repeat(Dir.EAST, 8));
        for (int i = 0; i < pairs; i++) {
            l.add(Dir.EAST);
            l.add(Dir.NORTH);
        }
        l.addAll(repeat(Dir.NORTH, 8));
        return l;
    }

    static List<Dir> quarterArc(int r) {
        List<Dir> l = new ArrayList<>();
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
        List<Dir> l = new ArrayList<>(repeat(body.get(0), 8));
        l.addAll(body);
        l.addAll(repeat(body.get(body.size() - 1), 8));
        return l;
    }

    static List<Dir> arc(int r) {
        return withApproaches(quarterArc(r));
    }

    static List<Dir> sCurve(int r) {
        List<Dir> first = quarterArc(r);
        List<Dir> l = new ArrayList<>(first);
        for (Dir d : first) l.add(d == Dir.EAST ? Dir.NORTH : Dir.EAST);
        return withApproaches(l);
    }

    static List<Dir> corner() {
        List<Dir> l = new ArrayList<>(repeat(Dir.EAST, 10));
        l.addAll(repeat(Dir.NORTH, 10));
        return l;
    }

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

    /**
     * A closed coaster loop: an east straight with a 1-high hill (flat 3, up 1, flat 3, down 1,
     * flat 3), quarter arcs of radius {@code r} and plain straights round the other three sides.
     */
    static List<Step> coaster(int r) {
        List<Dir> q = quarterArc(r);
        Dir[][] rot = {
            {Dir.EAST, Dir.NORTH}, {Dir.NORTH, Dir.WEST}, {Dir.WEST, Dir.SOUTH}, {Dir.SOUTH, Dir.EAST}
        };
        Dir[] straight = {Dir.NORTH, Dir.WEST, Dir.SOUTH};
        int[] len = {4, 11, 4};
        List<Step> l = concat(climb(Dir.EAST, 3, 0), climb(Dir.EAST, 1, 1), climb(Dir.EAST, 3, 0),
                climb(Dir.EAST, 1, -1), climb(Dir.EAST, 3, 0));
        for (int k = 0; k < 4; k++) {
            for (Dir d : q) l.add(new Step(d == Dir.EAST ? rot[k][0] : rot[k][1], 0));
            if (k < 3) l.addAll(climb(straight[k], len[k], 0));
        }
        return l;
    }
}
