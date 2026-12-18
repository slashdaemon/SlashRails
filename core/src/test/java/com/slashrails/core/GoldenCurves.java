package com.slashrails.core;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Flat runs must keep exactly the curve they had in the release that saved them: saved worlds and
 * server/client agreement depend on it. This dumps every flat fixture's curve as raw double bits
 * (length, rail intervals, a point every 0.25 blocks) and compares against the dump captured from
 * the last release ({@code golden/flat-0.3.1.txt}, made by {@code slashrails-testkit golden capture}).
 *
 * <p>With {@code SLASHRAILS_GOLDEN_WRITE=<file>} in the environment it writes the dump instead.
 * Only API that 0.3.1 already had is used here, so the same file captures from that tag.
 */
class GoldenCurves {

    static final String RESOURCE = "/golden/flat-0.3.1.txt";

    static Map<String, String> dump() {
        Map<String, String> out = new LinkedHashMap<>();
        for (int n : new int[]{2, 3, 4, 5, 6, 8, 10}) {
            add(out, "staircase-1:" + n, Tracks.open(Tracks.staircase(n, 6)), false, null);
        }
        add(out, "diagonal-24", Tracks.open(Tracks.diagonal(24)), false, null);
        for (int r : new int[]{8, 12, 16, 20, 32}) {
            add(out, "arc-r" + r, Tracks.open(Tracks.withApproaches(Tracks.quarterArc(r))), false, null);
        }
        add(out, "s-curve-r10", Tracks.open(Tracks.sCurve(10)), false, null);
        for (int r : new int[]{6, 10, 16}) {
            add(out, "loop-r" + r, Tracks.closed(Tracks.loop(r)), true, null);
        }
        List<RailNode> trench = Tracks.open(Tracks.staircase(3, 8));
        boolean[] tight = new boolean[trench.size()];
        for (int i = trench.size() / 3; i < 2 * trench.size() / 3; i++) tight[i] = true;
        add(out, "staircase-1:3-tight-middle", trench, false, tight);
        return out;
    }

    private static void add(Map<String, String> out, String name, List<RailNode> nodes, boolean closed, boolean[] tight) {
        SmoothCurve c = CurveFitter.fit(nodes, closed, tight);
        StringBuilder b = new StringBuilder();
        b.append(bits(c.length()));
        for (int i = 0; i < c.railCount(); i++) {
            b.append(' ').append(bits(c.railStart(i))).append(':').append(bits(c.railEnd(i)));
        }
        for (double s = 0; s <= c.length(); s += 0.25) {
            Pt p = c.pointAt(s);
            b.append(' ').append(bits(p.x())).append(',').append(bits(p.y())).append(',').append(bits(p.z()));
        }
        out.put(name, b.toString());
    }

    private static String bits(double d) {
        return Long.toHexString(Double.doubleToRawLongBits(d));
    }

    @Test
    void flatCurvesMatchTheLastRelease() throws IOException {
        Map<String, String> now = dump();
        String write = System.getenv("SLASHRAILS_GOLDEN_WRITE");
        if (write != null && !write.isEmpty()) {
            StringBuilder b = new StringBuilder();
            now.forEach((k, v) -> b.append(k).append(' ').append(v).append('\n'));
            Path p = Path.of(write);
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            Files.writeString(p, b.toString(), StandardCharsets.UTF_8);
            return;
        }
        Map<String, String> golden = new LinkedHashMap<>();
        try (InputStream in = GoldenCurves.class.getResourceAsStream(RESOURCE)) {
            Assumptions.assumeTrue(in != null, "no golden dump yet (testkit golden capture)");
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank()) continue;
                int sp = line.indexOf(' ');
                golden.put(line.substring(0, sp), line.substring(sp + 1).trim());
            }
        }
        List<String> missing = new ArrayList<>(golden.keySet());
        missing.removeAll(now.keySet());
        assertEquals(List.of(), missing, "fixtures in the golden dump that no longer exist");
        for (Map.Entry<String, String> e : golden.entrySet()) {
            assertEquals(e.getValue(), now.get(e.getKey()), "curve of " + e.getKey() + " changed since 0.3.1");
        }
    }
}
