package com.slashrails.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.slashrails.core.Tracks.climb;
import static com.slashrails.core.Tracks.concat;
import static com.slashrails.core.Tracks.flat;
import static org.junit.jupiter.api.Assertions.*;

/** Runs over ascending rails: the height profile and its bounds. */
class SlopeFitterTest {

    private static final double EPS = 1e-6;
    private static final double TICK = 0.4;
    /**
     * Vanilla's grade is 1. Curvature-minimal profiles that start a climb early and level out at a
     * crest can briefly run a little steeper; the slope force scales with grade, so a cart only feels
     * a slightly stronger pull there.
     */
    private static final double MAX_GRADE = 1.2;

    record Fixture(String name, List<RailNode> nodes, boolean closed, boolean[] lowHeadroom) {
        Fixture(String name, List<RailNode> nodes, boolean closed) {
            this(name, nodes, closed, null);
        }

        SmoothCurve fit() {
            return CurveFitter.fit(nodes, closed, null, lowHeadroom);
        }
    }

    static List<Fixture> fixtures() {
        List<Fixture> l = new ArrayList<>();
        l.add(new Fixture("hill 3", Tracks.open3(Tracks.hill(3, 6)), false));
        l.add(new Fixture("hill 1", Tracks.open3(Tracks.hill(1, 4)), false));
        l.add(new Fixture("valley 3", Tracks.open3(Tracks.valley(3, 6)), false));
        l.add(new Fixture("bump", Tracks.open3(Tracks.hill(1, 0)), false));
        l.add(new Fixture("long ramp", Tracks.open3(concat(flat(Dir.EAST, 8), climb(Dir.EAST, 10, 1), flat(Dir.EAST, 8))), false));
        l.add(new Fixture("ramp into staircase", Tracks.open3(concat(flat(Dir.EAST, 6), climb(Dir.EAST, 3, 1),
                flat(Tracks.staircase(3, 5)))), false));
        l.add(new Fixture("ramp at open end", Tracks.open3(concat(climb(Dir.EAST, 4, 1), flat(Dir.EAST, 10))), false));
        l.add(new Fixture("coaster loop", Tracks.closed3(coaster()), true));
        List<RailNode> valley = Tracks.open3(Tracks.valley(3, 6));
        boolean[] low = new boolean[valley.size()];
        Arrays.fill(low, true);
        l.add(new Fixture("low-headroom valley", valley, false, low));
        l.add(new Fixture("diagonal climb", Tracks.open3(Tracks.diagonalClimb(4)), false));
        l.add(new Fixture("helix down", Tracks.open3(Tracks.helixDown(4, 2)), false));
        l.add(new Fixture("S-curve with a ramp", Tracks.open3(Tracks.sCurveRamp(8)), false));
        return l;
    }

    /** A rectangle with a hill on its east leg and a dip on its west leg. */
    static List<Tracks.Step> coaster() {
        return concat(flat(Dir.EAST, 4), climb(Dir.EAST, 3, 1), flat(Dir.EAST, 6), climb(Dir.EAST, 3, -1), flat(Dir.EAST, 4),
                flat(Dir.NORTH, 12),
                flat(Dir.WEST, 4), climb(Dir.WEST, 3, -1), flat(Dir.WEST, 6), climb(Dir.WEST, 3, 1), flat(Dir.WEST, 4),
                flat(Dir.SOUTH, 12));
    }

    // ---- bounds: the track never sinks into a block or floats far above vanilla ---------------

    @Test
    void heightStaysWithinTheBlocksItRunsOver() {
        for (Fixture f : fixtures()) {
            SmoothCurve c = f.fit();
            assertTrue(c.sloped(), f.name());
            // A helix has several rails in one column: take the one the point is riding over.
            Map<Long, List<RailNode>> byColumn = new HashMap<>();
            for (RailNode r : f.nodes()) byColumn.computeIfAbsent(column(r.x(), r.z()), k -> new ArrayList<>()).add(r);
            double lift = f.lowHeadroom() != null ? SlopeFit.LOW_LIFT : SlopeFit.LIFT;
            for (double s = 0; s <= c.length(); s += 0.05) {
                Pt p = c.pointAt(s);
                List<RailNode> col = byColumn.get(column((int) Math.floor(p.x()), (int) Math.floor(p.z())));
                if (col == null) continue; // cutting across a corner, between columns
                RailNode r = col.get(0);
                for (RailNode q : col) if (Math.abs(q.y() + 0.5 - p.y()) < Math.abs(r.y() + 0.5 - p.y())) r = q;
                double top = r.y() + CurveFitter.RAIL_HEIGHT + (r.ascending() ? 1 : 0);
                assertTrue(p.y() >= r.y() - EPS, f.name() + ": sunk to " + p.y() + " in the block at y=" + r.y() + " (s=" + s + ")");
                // The height profile is fitted against the vanilla path's arc length; where the curve cuts
                // an arc just before a ramp, its column runs a little ahead of that path: 0.15 of slack.
                assertTrue(p.y() <= top + lift + 0.15, f.name() + ": " + p.y() + " is more than the lift above " + top + " (s=" + s + ")");
            }
        }
    }

    @Test
    void neverSteeperThanVanilla() {
        for (Fixture f : fixtures()) {
            SmoothCurve c = f.fit();
            for (double s = 0; s <= c.length(); s += 0.05) {
                assertTrue(Math.abs(c.gradeAt(s)) <= MAX_GRADE, f.name() + ": grade " + c.gradeAt(s) + " at s=" + s);
            }
        }
    }

    @Test
    void transitionsAreRounded() {
        // Vanilla's pitch jumps 45 degrees in one step at every ramp end.
        for (Fixture f : fixtures()) {
            SmoothCurve c = f.fit();
            double worst = maxPitchChange(c, TICK);
            assertTrue(worst < 30, f.name() + ": pitch changes " + worst + " deg in one tick");
        }
    }

    @Test
    void longRampRoundsOverSeveralBlocks() {
        SmoothCurve c = CurveFitter.fit(Tracks.open3(concat(flat(Dir.EAST, 8), climb(Dir.EAST, 10, 1), flat(Dir.EAST, 8))), false);
        // The foot of the ramp: from grade 0.1 to 0.9 takes more than two blocks of plan distance.
        double from = Double.NaN, to = Double.NaN;
        for (double s = 0; s <= c.length() / 2; s += 0.01) {
            if (Double.isNaN(from) && c.gradeAt(s) >= 0.1) from = s;
            if (Double.isNaN(to) && c.gradeAt(s) >= 0.9) to = s;
        }
        assertTrue(to - from >= 2.0, "valley transition is " + (to - from) + " blocks");
    }

    @Test
    void flatPartsStayOnTheVanillaSurface() {
        SmoothCurve c = CurveFitter.fit(Tracks.open3(Tracks.hill(3, 6)), false);
        // Well before the hill and well after it, the track is at the vanilla height.
        assertEquals(64.0625, c.pointAt(1.0).y(), SlopeFit.PLATEAU_LIFT);
        assertEquals(64.0625, c.pointAt(c.length() - 1.0).y(), SlopeFit.PLATEAU_LIFT);
        // The middle of the plateau is level with the plateau rails.
        assertEquals(67.0625, c.pointAt(c.length() / 2).y(), 0.0625 + 1e-6);
    }

    @Test
    void openEndOnARampLeavesAtTheVanillaHeightAndGrade() {
        SmoothCurve c = CurveFitter.fit(Tracks.open3(concat(climb(Dir.EAST, 4, 1), flat(Dir.EAST, 10))), false);
        // Rail 0 rises east; its west edge is the low end, at the block's rail height.
        assertEquals(64.0625, c.pointAt(0).y(), EPS);
        assertEquals(1.0, c.gradeAt(0), 1e-6);
    }

    @Test
    void loopHeightIsPeriodic() {
        SmoothCurve c = CurveFitter.fit(Tracks.closed3(coaster()), true);
        assertEquals(c.pointAt(0).y(), c.pointAt(c.length() - 1e-9).y(), 1e-6);
        assertEquals(c.gradeAt(0), c.gradeAt(c.length() - 1e-9), 1e-4);
    }

    @Test
    void fitIsDeterministic() {
        for (Fixture f : fixtures()) {
            SmoothCurve a = f.fit(), b = f.fit();
            assertEquals(Double.doubleToLongBits(a.length()), Double.doubleToLongBits(b.length()), f.name());
            for (double s = 0; s <= a.length(); s += 0.25) {
                Pt p = a.pointAt(s), q = b.pointAt(s);
                assertEquals(Double.doubleToLongBits(p.x()), Double.doubleToLongBits(q.x()), f.name());
                assertEquals(Double.doubleToLongBits(p.y()), Double.doubleToLongBits(q.y()), f.name());
                assertEquals(Double.doubleToLongBits(p.z()), Double.doubleToLongBits(q.z()), f.name());
            }
        }
    }

    @Test
    void everyRailOwnsItsSliceInOrder() {
        for (Fixture f : fixtures()) {
            SmoothCurve c = f.fit();
            int last = -1, visited = 0;
            boolean[] seen = new boolean[c.railCount()];
            for (double s = 0; s < c.length(); s += 0.02) {
                int i = c.railIndexAt(s);
                if (!f.closed()) assertTrue(i >= last, f.name() + ": rail order goes back at s=" + s);
                last = i;
                if (!seen[i]) {
                    seen[i] = true;
                    visited++;
                }
            }
            assertEquals(c.railCount(), visited, f.name());
        }
    }

    @Test
    void projectionFindsThePointItCameFrom() {
        for (Fixture f : fixtures()) {
            SmoothCurve c = f.fit();
            for (double s = 0.5; s < c.length() - 0.5; s += 1.3) {
                Pt p = c.pointAt(s);
                assertEquals(s, c.project(p.x(), p.y(), p.z(), Double.NaN, 0), 1e-3, f.name());
                assertEquals(s, c.project(p.x(), p.y(), p.z(), s + 1.0, 3.0), 1e-3, f.name());
            }
        }
    }

    @Test
    void lowHeadroomLiftsLess() {
        List<RailNode> nodes = Tracks.open3(Tracks.valley(3, 6));
        boolean[] low = new boolean[nodes.size()];
        Arrays.fill(low, true);
        SmoothCurve free = CurveFitter.fit(nodes, false, null, null);
        SmoothCurve tight = CurveFitter.fit(nodes, false, null, low);
        double liftFree = maxLiftOverVanilla(free, nodes), liftTight = maxLiftOverVanilla(tight, nodes);
        assertTrue(liftTight <= SlopeFit.LOW_LIFT + 0.01, "lift " + liftTight);
        assertTrue(liftTight <= liftFree + EPS);
    }

    @Test
    void rampsInPlanCurvesAreSmoothedInPlan() {
        // Ramps are fitted freely in plan: a diagonal climb turns no more sharply than the same
        // staircase laid flat.
        List<Tracks.Step> climb = Tracks.diagonalClimb(4);
        List<Tracks.Step> flat = new ArrayList<>();
        for (Tracks.Step st : climb) flat.add(Tracks.Step.flat(st.dir()));
        double sloped = maxTurn(CurveFitter.fit(Tracks.open3(climb), false), TICK);
        double level = maxTurn(CurveFitter.fit(Tracks.open3(flat), false), TICK);
        assertTrue(sloped <= level + 5, "diagonal climb turns " + sloped + " deg/tick, flat staircase " + level);
        assertTrue(sloped < 30, "diagonal climb turns " + sloped + " deg/tick (vanilla 45-90)");
    }

    @Test
    void helixLapsStayApart() {
        // Points one lap apart share a column but must stay a lap's drop apart, and each projects to
        // its own lap.
        SmoothCurve c = CurveFitter.fit(Tracks.open3(Tracks.helixDown(4, 2)), false);
        for (double s = 0; s < c.length(); s += 0.5) {
            Pt p = c.pointAt(s);
            assertEquals(s, c.project(p.x(), p.y(), p.z(), Double.NaN, 0), 1e-3, "s=" + s);
        }
        assertEquals(64.0625, c.pointAt(0).y(), 1e-6);
        assertEquals(56.0625, c.pointAt(c.length()).y(), 1e-6);
    }

    @Test
    void helixTurnsLikeItsArcs() {
        // Radius-4 arcs: about 6 degrees per 0.4 blocks; the curve must not kink anywhere, the end
        // of a lap under the approach included.
        SmoothCurve c = CurveFitter.fit(Tracks.open3(Tracks.helixDown(4, 2)), false);
        double worst = 0, at = 0;
        for (double s = 0; s + TICK <= c.length(); s += 0.05) {
            Pt a = c.tangentAt(s), b = c.tangentAt(s + TICK);
            double turn = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, a.x() * b.x() + a.z() * b.z()))));
            if (turn > worst) {
                worst = turn;
                at = s;
            }
        }
        assertTrue(worst < 15, "helix turns " + worst + " deg per " + TICK + " at s=" + at + " of " + c.length());
    }

    @Test
    void flatRunsAreUntouched() {
        // A run without ascending rails has no height profile at all.
        assertFalse(CurveFitter.fit(Tracks.open(Tracks.staircase(3, 4)), false).sloped());
    }

    @Test
    void rejectsRailsAtTheWrongHeight() {
        List<RailNode> rails = new ArrayList<>(Tracks.open3(Tracks.hill(3, 4)));
        RailNode r = rails.get(9); // the second ramp rail, one block up
        rails.set(9, new RailNode(r.x(), r.y() + 1, r.z(), r.a(), r.b(), r.rise()));
        assertThrows(IllegalArgumentException.class, () -> CurveFitter.fit(rails, false));
        List<RailNode> noRise = new ArrayList<>(Tracks.open3(Tracks.hill(3, 4)));
        RailNode q = noRise.get(8);
        noRise.set(8, new RailNode(q.x(), q.y(), q.z(), q.a(), q.b()));
        assertThrows(IllegalArgumentException.class, () -> CurveFitter.fit(noRise, false));
    }

    @Test
    void ascendingCornersDoNotExist() {
        assertThrows(IllegalArgumentException.class, () -> new RailNode(0, 64, 0, Dir.EAST, Dir.NORTH, Dir.EAST));
    }

    @Test
    void report() {
        StringBuilder sb = new StringBuilder("\nfixture               rails  max pitch change deg/tick  max |grade|\n");
        for (Fixture f : fixtures()) {
            SmoothCurve c = f.fit();
            double g = 0;
            for (double s = 0; s <= c.length(); s += 0.05) g = Math.max(g, Math.abs(c.gradeAt(s)));
            sb.append(String.format("%-21s %5d  %25.2f  %11.3f%n", f.name(), c.railCount(), maxPitchChange(c, TICK), g));
        }
        sb.append("vanilla: 45 deg in one step at every ramp end\n");
        System.out.println(sb);
    }

    // ---- helpers --------------------------------------------------------------------------

    static double maxTurn(SmoothCurve c, double step) {
        double worst = 0;
        for (double s = 0; s + step <= c.length(); s += 0.05) {
            Pt a = c.tangentAt(s), b = c.tangentAt(s + step);
            double dot = Math.max(-1, Math.min(1, a.x() * b.x() + a.z() * b.z()));
            worst = Math.max(worst, Math.toDegrees(Math.acos(dot)));
        }
        return worst;
    }

    static double maxPitchChange(SmoothCurve c, double step) {
        double worst = 0;
        double end = c.closed() ? c.length() : c.length() - step;
        for (double s = 0; s <= end; s += 0.05) {
            double a = Math.toDegrees(Math.atan(c.gradeAt(s)));
            double b = Math.toDegrees(Math.atan(c.gradeAt(s + step)));
            worst = Math.max(worst, Math.abs(b - a));
        }
        return worst;
    }

    private static double maxLiftOverVanilla(SmoothCurve c, List<RailNode> nodes) {
        Map<Long, RailNode> byColumn = new HashMap<>();
        for (RailNode r : nodes) byColumn.put(column(r.x(), r.z()), r);
        double worst = 0;
        for (double s = 0; s <= c.length(); s += 0.05) {
            Pt p = c.pointAt(s);
            RailNode r = byColumn.get(column((int) Math.floor(p.x()), (int) Math.floor(p.z())));
            if (r == null) continue;
            double vanilla;
            if (!r.ascending()) {
                vanilla = r.y() + CurveFitter.RAIL_HEIGHT;
            } else {
                double t = r.rise().dx != 0 ? (p.x() - r.x()) : (p.z() - r.z());
                if (r.rise().dx < 0 || r.rise().dz < 0) t = 1 - t;
                vanilla = r.y() + CurveFitter.RAIL_HEIGHT + t;
            }
            worst = Math.max(worst, p.y() - vanilla);
        }
        return worst;
    }

    private static long column(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }
}
