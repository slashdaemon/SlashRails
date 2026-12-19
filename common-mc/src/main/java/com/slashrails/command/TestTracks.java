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
