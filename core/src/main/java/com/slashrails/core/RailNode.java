package com.slashrails.core;

/**
 * One rail block in a run: its block position, its two exits in plan view, and, on an ascending rail,
 * the exit on its high side.
 *
 * <p>A straight rail has opposite exits; a corner rail has perpendicular ones. An ascending rail is
 * always straight (vanilla has no sloped corners): {@code rise} is one of its exits, and the rail
 * beyond that exit sits one block higher.
 */
public record RailNode(int x, int y, int z, Dir a, Dir b, Dir rise) {

    /** A flat rail. */
    public RailNode(int x, int y, int z, Dir a, Dir b) {
        this(x, y, z, a, b, null);
    }

    public RailNode {
        if (rise != null && (a.opposite() != b || (rise != a && rise != b))) {
            throw new IllegalArgumentException("a rise must be an exit of a straight rail: " + a + "/" + b + " rise " + rise);
        }
    }

    public boolean hasExit(Dir d) {
        return a == d || b == d;
    }

    /** The exit that is not {@code d}. */
    public Dir otherExit(Dir d) {
        if (a == d) return b;
        if (b == d) return a;
        throw new IllegalArgumentException(d + " is not an exit of " + this);
    }

    public boolean isCorner() {
        return a.opposite() != b;
    }

    public boolean ascending() {
        return rise != null;
    }

    /** Height of the vanilla rail surface where the cart crosses exit {@code d}. */
    public double surfaceAt(Dir d) {
        return y + CurveFitter.RAIL_HEIGHT + (rise == d ? 1 : 0);
    }
}
