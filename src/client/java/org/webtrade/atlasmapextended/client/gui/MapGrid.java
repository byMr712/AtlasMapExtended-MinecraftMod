package org.webtrade.atlasmapextended.client.gui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Adaptive power-of-two grid math for CTRL-snapping on the fullscreen map.
 * Pure geometry with no Minecraft client dependencies so it can be unit-tested directly.
 */
public final class MapGrid {
    private static final float MIN_CELL_PX = 28f;
    private static final int MIN_STEP = 1;
    private static final int MAX_STEP = 65536;
    private static final int MAX_FILL_CELLS = 16384;

    private MapGrid() {
    }

    public record LineSnap(double x, double z, boolean diagonal) {
    }

    /**
     * Power-of-two block spacing keeping cells around 28..56 px on screen.
     * Zooming in splits each cell into 4 (step / 2); zooming out merges 4 into 1 (step * 2).
     */
    public static int step(float zoom) {
        if (zoom <= 0f || Float.isNaN(zoom)) {
            return 16;
        }
        int s = MIN_STEP;
        while (s * zoom < MIN_CELL_PX && s < MAX_STEP) {
            s <<= 1;
        }
        return s;
    }

    public static double snap(double value, int step) {
        return Math.round(value / step) * (double) step;
    }

    /**
     * Snaps a line end relative to an anchor onto horizontal, vertical, or 45-degree diagonal axes.
     * Returns {@code diagonal = true} only when the cursor aims closer to a 45-degree diagonal.
     */
    public static LineSnap snapLine(double ax, double az, double tx, double tz, int step) {
        double dx = tx - ax;
        double dz = tz - az;
        if (Math.abs(dx) < 1e-6 && Math.abs(dz) < 1e-6) {
            return new LineSnap(ax, az, false);
        }
        double angle = Math.atan2(Math.abs(dz), Math.abs(dx));
        if (angle < Math.PI / 8.0) {
            return new LineSnap(snap(tx, step), az, false);
        }
        if (angle > 3.0 * Math.PI / 8.0) {
            return new LineSnap(ax, snap(tz, step), false);
        }
        double dist = Math.round(((Math.abs(dx) + Math.abs(dz)) * 0.5) / step) * (double) step;
        if (dist <= 0) {
            return new LineSnap(ax, az, true);
        }
        return new LineSnap(ax + Math.copySign(dist, dx), az + Math.copySign(dist, dz), true);
    }

    /**
     * Converts a freehand or arbitrary world-space polygon into an orthogonal
     * staircase polygon strictly following square grid edges of size {@code step}.
     * Selects cells whose center falls inside the polygon, never adding forced
     * adjacent neighbors across grazed corners.
     */
    public static double[] rasterizeRegion(double[] rawPts, int step) {
        return rasterizeRegion(rawPts, step, false);
    }

    /**
     * Converts a freehand or arbitrary world-space polygon into an orthogonal
     * staircase polygon strictly following square grid edges of size {@code step}.
     * Always keeps every cell the cursor directly visited (never dropping painted
     * cells or forcing adjacent neighbors across grazed corners). Fills interior
     * cells only when {@code forceClosed} is true or the stroke closes back near its start.
     */
    public static double[] rasterizeRegion(double[] rawPts, int step, boolean forceClosed) {
        if (rawPts == null || rawPts.length < 2 || step <= 0) {
            return new double[0];
        }
        int n = rawPts.length / 2;
        double minWX = Double.POSITIVE_INFINITY;
        double maxWX = Double.NEGATIVE_INFINITY;
        double minWZ = Double.POSITIVE_INFINITY;
        double maxWZ = Double.NEGATIVE_INFINITY;
        Set<Long> filled = new HashSet<>();
        for (int i = 0; i < n; i++) {
            double wx = rawPts[i * 2];
            double wz = rawPts[i * 2 + 1];
            if (wx < minWX) minWX = wx;
            if (wx > maxWX) maxWX = wx;
            if (wz < minWZ) minWZ = wz;
            if (wz > maxWZ) maxWZ = wz;
            filled.add(key((int) Math.floor(wx / step), (int) Math.floor(wz / step)));
        }
        double closeDist = Math.hypot(rawPts[0] - rawPts[(n - 1) * 2], rawPts[1] - rawPts[(n - 1) * 2 + 1]);
        boolean closed = forceClosed || (n >= 4 && closeDist <= step * 1.5);
        if (closed && n >= 3) {
            int minX = (int) Math.floor(minWX / step);
            int maxX = (int) Math.floor(maxWX / step);
            int minZ = (int) Math.floor(minWZ / step);
            int maxZ = (int) Math.floor(maxWZ / step);
            long bw = (long) maxX - minX + 1;
            long bh = (long) maxZ - minZ + 1;
            if (bw > 0 && bh > 0 && bw <= MAX_FILL_CELLS && bh <= MAX_FILL_CELLS && bw * bh <= MAX_FILL_CELLS) {
                for (int cz = minZ; cz <= maxZ; cz++) {
                    double pz = (cz + 0.5) * step;
                    for (int cx = minX; cx <= maxX; cx++) {
                        double px = (cx + 0.5) * step;
                        if (pointInPolygon(px, pz, rawPts, n)) {
                            filled.add(key(cx, cz));
                        }
                    }
                }
            }
        }

        // Build directed boundary edges (clockwise around filled cells).
        Map<Long, List<Long>> outgoing = new HashMap<>();
        for (long ck : filled) {
            int cx = unpackX(ck);
            int cz = unpackZ(ck);
            if (!filled.contains(key(cx, cz - 1))) {
                addEdge(outgoing, key(cx, cz), key(cx + 1, cz));
            }
            if (!filled.contains(key(cx + 1, cz))) {
                addEdge(outgoing, key(cx + 1, cz), key(cx + 1, cz + 1));
            }
            if (!filled.contains(key(cx, cz + 1))) {
                addEdge(outgoing, key(cx + 1, cz + 1), key(cx, cz + 1));
            }
            if (!filled.contains(key(cx - 1, cz))) {
                addEdge(outgoing, key(cx, cz + 1), key(cx, cz));
            }
        }

        // Extract the largest closed boundary loop.
        List<int[]> bestLoop = List.of();
        while (!outgoing.isEmpty()) {
            long start = outgoing.keySet().iterator().next();
            List<int[]> loop = new ArrayList<>();
            long curr = start;
            long prev = Long.MIN_VALUE;
            int guard = 0;
            while (guard++ < 100000) {
                loop.add(new int[]{unpackX(curr), unpackZ(curr)});
                List<Long> nexts = outgoing.get(curr);
                if (nexts == null || nexts.isEmpty()) {
                    break;
                }
                long next = pickNext(curr, prev, nexts);
                nexts.remove(Long.valueOf(next));
                if (nexts.isEmpty()) {
                    outgoing.remove(curr);
                }
                prev = curr;
                curr = next;
                if (curr == start) {
                    break;
                }
            }
            if (loop.size() > bestLoop.size()) {
                bestLoop = loop;
            }
        }

        // Drop collinear midpoints so straight edges stay single segments.
        List<int[]> simplified = new ArrayList<>(bestLoop.size());
        int m = bestLoop.size();
        for (int i = 0; i < m; i++) {
            int[] a = bestLoop.get((i + m - 1) % m);
            int[] b = bestLoop.get(i);
            int[] c = bestLoop.get((i + 1) % m);
            if ((a[0] == b[0] && b[0] == c[0]) || (a[1] == b[1] && b[1] == c[1])) {
                continue;
            }
            simplified.add(b);
        }
        if (simplified.size() < 4) {
            return new double[0];
        }
        double[] out = new double[simplified.size() * 2];
        for (int i = 0; i < simplified.size(); i++) {
            out[i * 2] = simplified.get(i)[0] * (double) step;
            out[i * 2 + 1] = simplified.get(i)[1] * (double) step;
        }
        return out;
    }

    private static boolean pointInPolygon(double px, double pz, double[] pts, int n) {
        boolean inside = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = pts[i * 2];
            double zi = pts[i * 2 + 1];
            double xj = pts[j * 2];
            double zj = pts[j * 2 + 1];
            if ((zi > pz) != (zj > pz) && px < (xj - xi) * (pz - zi) / (zj - zi) + xi) {
                inside = !inside;
            }
        }
        return inside;
    }

    private static long pickNext(long curr, long prev, List<Long> nexts) {
        if (nexts.size() == 1 || prev == Long.MIN_VALUE) {
            return nexts.get(0);
        }
        int dx = unpackX(curr) - unpackX(prev);
        int dz = unpackZ(curr) - unpackZ(prev);
        // Prefer turning right or straight at pinch vertices so the outer loop stays simple.
        int rx = -dz;
        int rz = dx;
        for (long cand : nexts) {
            if (unpackX(cand) - unpackX(curr) == rx && unpackZ(cand) - unpackZ(curr) == rz) {
                return cand;
            }
        }
        for (long cand : nexts) {
            if (unpackX(cand) - unpackX(curr) == dx && unpackZ(cand) - unpackZ(curr) == dz) {
                return cand;
            }
        }
        return nexts.get(0);
    }

    private static void addEdge(Map<Long, List<Long>> map, long from, long to) {
        map.computeIfAbsent(from, k -> new ArrayList<>(2)).add(to);
    }

    private static long key(int x, int z) {
        return (((long) x) << 32) | (z & 0xFFFFFFFFL);
    }

    private static int unpackX(long k) {
        return (int) (k >> 32);
    }

    private static int unpackZ(long k) {
        return (int) k;
    }
}
