package com.slashrails.core;

import java.util.Arrays;
import java.util.List;

/**
 * Fits a run that contains ascending rails: the plan view as {@link CurveFitter} does, plus a height
 * profile that rounds the kinks where flat track meets a 45-degree ramp.
 *
 * <p>The height profile is a 1D Whittaker smoothing of the vanilla surface height against <em>plan</em>
 * arc length (vanilla moves carts by plan distance on slopes, so the ride, the rail intervals and the
 * wire keep their meaning). Bounds per sample keep the track out of blocks:
 * <ul>
 *   <li>below: the floor of the highest rail block within half a cart length (the cart's box must not
 *       reach into a plateau's support block), but never above the vanilla surface itself, so a crest
 *       rounds almost entirely on the ramp side and dips at most 1/16 on the plateau;</li>
 *   <li>above: the vanilla surface plus {@link #LIFT}, or {@link #LOW_LIFT} under low headroom.</li>
 * </ul>
 * Same determinism rules as {@link CurveFitter}: plain doubles and {@code Math.sqrt} only.
 */
final class SlopeFit {

    /** Curvature weight of the height profile; tuned toward ~4 blocks of curve per 1.0 of grade change. */
    static final double LAMBDA_H = 300.0;
    /** Weight of the pull toward the vanilla surface; LAMBDA_H / FIDELITY sets the transition length. */
    static final double FIDELITY = 0.3;
    /** Weight that holds a point at a bound it crossed. */
    private static final double BOUND_WEIGHT = 1e4;
    private static final int ACTIVE_ROUNDS = 200;
    /** How far inside its bound a held point must be before it is let go. */
    private static final double RELEASE = 1e-6;
    /** Rails either side of a sample that can bound it from below (a grade of 1 for this many blocks). */
    private static final int BOUND_REACH = 6;
    /** Lift allowed over flat track with no climb starting nearby (a plateau, say). */
    static final double PLATEAU_LIFT = 0.0625;
    /** How far along a flat from the foot of a climb the curve may already be lifting. */
    private static final double CLIMB_REACH = 2.5;
    /** Just past a crest the curve may still be levelling out: a little lift over the plateau's edge. */
    static final double CREST_LIFT = 0.25;
    private static final double CREST_REACH = 1.5;
    /** How far above the vanilla surface a curve over a valley may lift, in blocks. */
    static final double LIFT = 0.5;
    /** The same where a block sits just above the cart (a 1-high tunnel). */
    static final double LOW_LIFT = 0.2;
    /** Half a minecart's length (0.98): the reach of its box ahead of and behind the curve point. */
    static final double HALF_CART = 0.49;
    /**
     * Ascending rails keep to their axis in plan view. Ramps inside plan curves (diagonal climbs,
     * spirals) are fitted freely once the server checks the cart's swept volume.
     */
    static final boolean RISE_TIGHT = true;
    /** Refits that raise bounds where the curve dipped into a block between control points. */
    private static final int SINK_ROUNDS = 6;
    private static final double SINK_STEP = 0.05;

    private SlopeFit() {
    }

    static SmoothCurve fit(List<RailNode> nodes, boolean closed, boolean[] tight, boolean[] lowHeadroom) {
        int n = nodes.size();
        Pt[] centres = new Pt[n];
        Dir[] in = new Dir[n];
        for (int i = 0; i < n; i++) {
            RailNode r = nodes.get(i);
            centres[i] = new Pt(r.x() + 0.5, r.y() + CurveFitter.RAIL_HEIGHT + (r.ascending() ? 0.5 : 0), r.z() + 0.5);
            in[i] = closed || i > 0
                    ? CurveFitter.step(r, nodes.get((i - 1 + n) % n))
                    : r.otherExit(CurveFitter.step(r, nodes.get(1)));
        }
        Pt[] edges = new Pt[closed ? n : n + 1];
        for (int i = 0; i < n; i++) edges[i] = withY(CurveFitter.edge(centres[i], in[i]), nodes.get(i).surfaceAt(in[i]));
        if (!closed) {
            RailNode last = nodes.get(n - 1);
            Dir out = last.otherExit(in[n - 1]);
            edges[n] = withY(CurveFitter.edge(centres[n - 1], out), last.surfaceAt(out));
        }
        Pt[] anchors = new Pt[n];
        for (int i = 0; i < n; i++) anchors[i] = edges[i].add(edges[(i + 1) % edges.length]).scale(0.5);

        // Resample the vanilla path every SPACING blocks of plan distance. Heights interpolate
        // linearly across each rail, which is exactly vanilla's surface (flat, or 45 degrees).
        int segs = n;
        double[] cum = new double[segs + 1];
        for (int i = 0; i < segs; i++) cum[i + 1] = cum[i] + planLength(edges[i], edges[(i + 1) % edges.length]);
        double total = cum[segs];
        int count = Math.max(closed ? 4 : 2, (int) Math.round(total / CurveFitter.SPACING));
        int p = closed ? count : count + 1;
        Pt[] path = new Pt[p];
        int[] railOf = new int[p];
        int seg = 0;
        for (int k = 0; k < p; k++) {
            double s = total * k / count;
            while (seg < segs - 1 && cum[seg + 1] < s) seg++;
            double segLen = cum[seg + 1] - cum[seg];
            double f = segLen > 0 ? (s - cum[seg]) / segLen : 0;
            Pt a = edges[seg], b = edges[(seg + 1) % edges.length];
            path[k] = a.add(b.sub(a).scale(f));
            railOf[k] = seg;
        }
        if (!closed) path[p - 1] = edges[n];

        double[] tol = new double[p];
        for (int k = 0; k < p; k++) {
            RailNode r = nodes.get(railOf[k]);
            boolean keepToAxis = (tight != null && tight[railOf[k]]) || (RISE_TIGHT && r.ascending());
            tol[k] = keepToAxis ? CurveFitter.TIGHT : CurveFitter.TOLERANCE;
        }

        // ---- plan view: exactly as CurveFitter fits a flat run ----
        Pt[] ctrl;
        Pt startTangent = null, endTangent = null;
        double gStart = 0, gEnd = 0;
        if (closed) {
            double[] w = new double[p];
            Arrays.fill(w, 1.0);
            ctrl = flatten(CurveFitter.smooth(path, w, true, path, tol), 0, p);
        } else {
            RailNode first = nodes.get(0), last = nodes.get(n - 1);
            Dir startOut = first.otherExit(CurveFitter.step(first, nodes.get(1)));
            Dir endOut = last.otherExit(CurveFitter.step(last, nodes.get(n - 2)));
            // Vanilla grade going outward past each end: +1 where the end rail climbs out, -1 where
            // it descends out, 0 for a flat end rail.
            gStart = first.rise() == startOut ? 1 : first.rise() == startOut.opposite() ? -1 : 0;
            gEnd = last.rise() == endOut ? 1 : last.rise() == endOut.opposite() ? -1 : 0;
            int m = p + 4;
            Pt[] target = new Pt[m];
            double[] w = new double[m];
            double[] ptol = new double[m];
            System.arraycopy(tol, 0, ptol, 2, p);
            target[0] = CurveFitter.offset(path[0], startOut, 2 * CurveFitter.SPACING);
            target[1] = CurveFitter.offset(path[0], startOut, CurveFitter.SPACING);
            for (int i = 0; i < p; i++) {
                target[2 + i] = path[i];
                w[2 + i] = 1.0;
            }
            target[m - 2] = CurveFitter.offset(path[p - 1], endOut, CurveFitter.SPACING);
            target[m - 1] = CurveFitter.offset(path[p - 1], endOut, 2 * CurveFitter.SPACING);
            w[0] = w[1] = w[2] = w[m - 3] = w[m - 2] = w[m - 1] = CurveFitter.PINNED;
            ctrl = flatten(CurveFitter.smooth(target, w, false, target, ptol), 2, p);
            startTangent = new Pt(-startOut.dx, 0, -startOut.dz);
            endTangent = new Pt(endOut.dx, 0, endOut.dz);
        }

        // ---- heights and their bounds, read where each control point really is ----
        // Plan smoothing slides points along the track as well as across it (near corners above
        // all), so a control point's vanilla height is read at its projection onto the vanilla path,
        // not at the path sample it started from.
        double[] vh = new double[p], lo = new double[p], hi = new double[p];
        for (int k = 0; k < p; k++) {
            double d;
            int j;
            double f;
            if (!closed && k == 0) {
                d = 0;
                j = 0;
                f = 0;
            } else if (!closed && k == p - 1) {
                d = total;
                j = n - 1;
                f = 1;
            } else {
                double[] at = locate(ctrl[k], edges, cum, railOf[k], closed, n);
                d = at[0];
                j = (int) at[1];
                f = at[2];
            }
            Pt a = edges[j], b = edges[(j + 1) % edges.length];
            vh[k] = a.y() + (b.y() - a.y()) * f;
            // Below: no lower than the floor of any rail block nearby, less one block of fall per
            // block of plan distance from it (vanilla's own steepest grade). Over a rail that is the
            // block's floor (the track may dip at most 1/16); toward a plateau it is 1/16 under the
            // ramp line, so a crest rounds by starting the climb early, not by cutting into the top.
            // The bound is continuous, so it never forces a kink.
            // Above: a curve may lift over the vanilla surface on a ramp and at the foot of a climb
            // (a valley rounds above its kink), but barely on a plateau or a flat far from any climb,
            // where nothing needs it: there the track keeps to its rails instead of floating.
            RailNode own = nodes.get(j);
            boolean climbNear = own.ascending();
            boolean crestNear = false;
            double floor = Double.NEGATIVE_INFINITY, lift = LIFT;
            for (int dj = -BOUND_REACH; dj <= BOUND_REACH; dj++) {
                int i = j + dj;
                if (closed) i = Math.floorMod(i, n);
                else if (i < 0 || i >= n) continue;
                RailNode other = nodes.get(i);
                double g = gap(d, cum[i], cum[i + 1], total, closed);
                floor = Math.max(floor, other.y() - g);
                if (g <= HALF_CART && lowHeadroom != null && lowHeadroom[i]) lift = Math.min(lift, LOW_LIFT);
                if (g <= CLIMB_REACH && other.ascending() && other.y() + 1 > own.y() && other.y() >= own.y() - 1) {
                    climbNear = true;
                }
                if (g <= CREST_REACH && other.ascending() && other.y() + 1 == own.y()) crestNear = true;
            }
            if (!climbNear) lift = Math.min(lift, crestNear ? CREST_LIFT : PLATEAU_LIFT);
            lo[k] = Math.min(vh[k], floor);
            hi[k] = vh[k] + lift;
        }

        if (closed) {
            double[] hw = new double[p];
            Arrays.fill(hw, 1.0);
            SmoothCurve curve = null;
            for (int round = 0; round < SINK_ROUNDS; round++) {
                double[] h = smoothHeights(vh, hw, true, lo, hi);
                curve = SmoothCurve.buildSloped(ctrl, null, null, true, centres, anchors, h, 0, 0);
                if (!raiseWhereSunk(curve, nodes, lo, hi, 0)) break;
            }
            return curve;
        }

        // The ends are pinned at the vanilla surface, and ghost points beyond them continue the
        // vanilla grade, so leaving onto vanilla track is seamless.
        int m = p + 4;
        double[] th = new double[m], tlo = new double[m], thi = new double[m], hw = new double[m];
        System.arraycopy(vh, 0, th, 2, p);
        System.arraycopy(lo, 0, tlo, 2, p);
        System.arraycopy(hi, 0, thi, 2, p);
        Arrays.fill(hw, 1.0);
        th[1] = vh[0] + gStart * CurveFitter.SPACING;
        th[0] = vh[0] + gStart * 2 * CurveFitter.SPACING;
        th[m - 2] = vh[p - 1] + gEnd * CurveFitter.SPACING;
        th[m - 1] = vh[p - 1] + gEnd * 2 * CurveFitter.SPACING;
        hw[0] = hw[1] = hw[2] = hw[m - 3] = hw[m - 2] = hw[m - 1] = CurveFitter.PINNED;
        SmoothCurve curve = null;
        for (int round = 0; round < SINK_ROUNDS; round++) {
            double[] hAll = smoothHeights(th, hw, false, tlo, thi);
            double[] h = Arrays.copyOfRange(hAll, 2, 2 + p);
            // Grades along +s: s runs inward at the start (against startOut), outward at the end.
            curve = SmoothCurve.buildSloped(ctrl, startTangent, endTangent, false, centres, anchors, h, -gStart, gEnd);
            if (!raiseWhereSunk(curve, nodes, tlo, thi, 2)) break;
        }
        return curve;
    }

    /**
     * Where plan point {@code q} lies along the vanilla path: {distance, segment, fraction}. Searches
     * the few rails around {@code hint}, so a run that passes over itself is not confused.
     */
    private static double[] locate(Pt q, Pt[] edges, double[] cum, int hint, boolean closed, int n) {
        double best = Double.MAX_VALUE;
        double[] out = {cum[Math.max(0, Math.min(n - 1, hint))], Math.max(0, Math.min(n - 1, hint)), 0};
        for (int dj = -3; dj <= 3; dj++) {
            int j = hint + dj;
            if (closed) j = Math.floorMod(j, n);
            else if (j < 0 || j >= n) continue;
            Pt a = edges[j], b = edges[(j + 1) % edges.length];
            double ax = b.x() - a.x(), az = b.z() - a.z();
            double len2 = ax * ax + az * az;
            double f = len2 > 0 ? ((q.x() - a.x()) * ax + (q.z() - a.z()) * az) / len2 : 0;
            f = Math.max(0, Math.min(1, f));
            double px = a.x() + ax * f - q.x(), pz = a.z() + az * f - q.z();
            double dist = px * px + pz * pz;
            if (dist < best) {
                best = dist;
                out = new double[]{cum[j] + f * (cum[j + 1] - cum[j]), j, f};
            }
        }
        return out;
    }

    /**
     * The bounds hold at the control points; between them the cubic can still cut a corner, for
     * example dipping into the plateau's top just past a crest. Walk the curve densely, and wherever
     * it sinks below the floor of the rail block it is over, raise the lower bound of the control
     * points around it to that floor. Returns whether anything was raised (then the caller refits).
     */
    private static boolean raiseWhereSunk(SmoothCurve curve, List<RailNode> nodes, double[] lo, double[] hi, int shift) {
        java.util.Map<Long, List<RailNode>> byColumn = new java.util.HashMap<>();
        for (RailNode r : nodes) byColumn.computeIfAbsent(column(r.x(), r.z()), k -> new java.util.ArrayList<>()).add(r);
        boolean raised = false;
        int m = curve.controlCount();
        for (double s = 0; s <= curve.length(); s += SINK_STEP) {
            Pt q = curve.pointAt(s);
            List<RailNode> col = byColumn.get(column((int) Math.floor(q.x()), (int) Math.floor(q.z())));
            if (col == null) continue; // cutting across a corner, between the run's columns
            RailNode r = col.get(0);
            for (RailNode c : col) {
                if (Math.abs(c.y() + 0.5 - q.y()) < Math.abs(r.y() + 0.5 - q.y())) r = c;
            }
            if (q.y() >= r.y() - 1e-9) continue;
            int k = curve.controlIndexAt(s);
            for (int kk : new int[]{k, curve.closed() ? (k + 1) % m : Math.min(m - 1, k + 1)}) {
                int i = kk + shift;
                double floor = Math.min(r.y(), hi[i]);
                if (lo[i] < floor) {
                    lo[i] = floor;
                    raised = true;
                }
            }
        }
        return raised;
    }

    private static long column(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    /**
     * 1D Whittaker smoothing with bounds: points outside [lo, hi] are re-weighted toward the target and
     * re-solved, then clamped. Pinned entries keep their target.
     */
    static double[] smoothHeights(double[] t, double[] w, boolean cyclic, double[] lo, double[] hi) {
        // A weak pull toward the vanilla surface, so the curvature term shapes the profile: a climb
        // starts early on the flat below and levels out on the plateau. Where the curve leaves its
        // bounds, that point is held at the bound instead (an active set), and the profile re-solved.
        double[] tgt = t.clone();
        double[] wt = new double[w.length];
        for (int i = 0; i < w.length; i++) wt[i] = w[i] == CurveFitter.PINNED ? CurveFitter.PINNED : FIDELITY * w[i];
        double[] h = t.clone();
        int[] released = new int[w.length];
        for (int round = 0; round < ACTIVE_ROUNDS; round++) {
            h = solve(tgt, wt, cyclic, h);
            boolean changed = false;
            for (int i = 0; i < h.length; i++) {
                if (wt[i] == CurveFitter.PINNED) continue;
                if (wt[i] == BOUND_WEIGHT) {
                    // Held at a bound. A point the bound is really holding sits just outside it (the
                    // penalty is pushing back); one that sits inside no longer needs holding.
                    boolean atLo = tgt[i] == lo[i];
                    // A point may be let go twice; after that it stays held, so the set cannot cycle.
                    if (released[i] < 2 && (atLo ? h[i] > lo[i] + RELEASE : h[i] < hi[i] - RELEASE)) {
                        released[i]++;
                        tgt[i] = t[i];
                        wt[i] = FIDELITY * w[i];
                        changed = true;
                    }
                    continue;
                }
                double bound = h[i] < lo[i] - 1e-9 ? lo[i] : h[i] > hi[i] + 1e-9 ? hi[i] : Double.NaN;
                if (!Double.isNaN(bound)) {
                    tgt[i] = bound;
                    wt[i] = BOUND_WEIGHT;
                    changed = true;
                }
            }
            if (!changed) break;
        }
        for (int i = 0; i < h.length; i++) {
            if (wt[i] != CurveFitter.PINNED) h[i] = Math.max(lo[i], Math.min(hi[i], h[i]));
        }
        return h;
    }

    /**
     * Conjugate gradient on the free unknowns of {@code (W + LAMBDA_H D^T D) h = W t}, preconditioned
     * by the diagonal: the weights span from FIDELITY to BOUND_WEIGHT, which plain CG converges on
     * slowly.
     */
    static double[] solve(double[] t, double[] w, boolean cyclic, double[] warm) {
        int m = t.length;
        double[] pinnedOnly = new double[m];
        for (int i = 0; i < m; i++) if (w[i] == CurveFitter.PINNED) pinnedOnly[i] = t[i];
        double[] pinnedTerm = CurveFitter.applyDtD(pinnedOnly, cyclic);
        double[] b = new double[m];
        double[] diag = new double[m];
        for (int i = 0; i < m; i++) {
            if (w[i] == CurveFitter.PINNED) continue;
            b[i] = w[i] * t[i] - LAMBDA_H * pinnedTerm[i];
            int rows = 0;
            for (int r = i - 1; r <= i + 1; r++) {
                boolean valid = cyclic || (r >= 1 && r <= m - 2);
                if (valid) rows += r == i ? 4 : 1;
            }
            diag[i] = w[i] + LAMBDA_H * rows;
        }
        double[] x = new double[m];
        for (int i = 0; i < m; i++) x[i] = w[i] == CurveFitter.PINNED ? 0 : warm[i];
        double[] ax = applyH(x, w, cyclic);
        double[] r = new double[m], z = new double[m];
        for (int i = 0; i < m; i++) {
            r[i] = w[i] == CurveFitter.PINNED ? 0 : b[i] - ax[i];
            z[i] = diag[i] > 0 ? r[i] / diag[i] : 0;
        }
        double[] p = z.clone();
        double rz = dot(r, z);
        double bb = Math.max(dot(b, b), 1e-30);
        for (int it = 0; it < 10 * m + 500 && dot(r, r) > 1e-24 * bb; it++) {
            double[] ap = applyH(p, w, cyclic);
            double pap = dot(p, ap);
            if (pap <= 0) break;
            double alpha = rz / pap;
            for (int i = 0; i < m; i++) {
                x[i] += alpha * p[i];
                r[i] -= alpha * ap[i];
                z[i] = diag[i] > 0 ? r[i] / diag[i] : 0;
            }
            double rzNew = dot(r, z);
            double beta = rzNew / rz;
            for (int i = 0; i < m; i++) p[i] = z[i] + beta * p[i];
            rz = rzNew;
        }
        for (int i = 0; i < m; i++) if (w[i] == CurveFitter.PINNED) x[i] = t[i];
        return x;
    }

    private static double[] applyH(double[] v, double[] w, boolean cyclic) {
        int m = v.length;
        double[] free = new double[m];
        for (int i = 0; i < m; i++) free[i] = w[i] == CurveFitter.PINNED ? 0 : v[i];
        double[] dtd = CurveFitter.applyDtD(free, cyclic);
        double[] out = new double[m];
        for (int i = 0; i < m; i++) {
            if (w[i] != CurveFitter.PINNED) out[i] = w[i] * free[i] + LAMBDA_H * dtd[i];
        }
        return out;
    }

    private static double dot(double[] a, double[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    /** Plan distance from {@code d} to the interval [a, b] (0 inside), wrapping on a loop. */
    private static double gap(double d, double a, double b, double total, boolean closed) {
        double best = Double.MAX_VALUE;
        for (int shift = closed ? -1 : 0; shift <= (closed ? 1 : 0); shift++) {
            double x = d + shift * total;
            double g = x < a ? a - x : x > b ? x - b : 0;
            best = Math.min(best, g);
        }
        return best;
    }

    private static double planLength(Pt a, Pt b) {
        double dx = b.x() - a.x(), dz = b.z() - a.z();
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static Pt withY(Pt p, double y) {
        return new Pt(p.x(), y, p.z());
    }

    /** Plan control points at y = 0: the height lives in the curve's separate profile. */
    private static Pt[] flatten(Pt[] pts, int from, int count) {
        Pt[] out = new Pt[count];
        for (int i = 0; i < count; i++) out[i] = new Pt(pts[from + i].x(), 0, pts[from + i].z());
        return out;
    }
}
