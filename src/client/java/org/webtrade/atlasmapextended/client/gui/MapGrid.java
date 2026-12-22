package org.webtrade.atlasmapextended.client.gui;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
    private static final int MAX_FLOOD_CELLS = 16384;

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
     */
    public static double[] rasterizeRegion(double[] rawPts, int step) {
        if (rawPts == null || rawPts.length < 4 || step <= 0) {
            return new double[0];
        }
        int n = rawPts.length / 2;
        Set<Long> cells = new HashSet<>();
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;

        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            int x0 = (int) Math.floor(rawPts[i * 2] / step);
            int z0 = (int) Math.floor(rawPts[i * 2 + 1] / step);
            int x1 = (int) Math.floor(rawPts[j * 2] / step);
            int z1 = (int) Math.floor(rawPts[j * 2 + 1] / step);
            minX = Math.min(minX, Math.min(x0, x1));
            maxX = Math.max(maxX, Math.max(x0, x1));
            minZ = Math.min(minZ, Math.min(z0, z1));
            maxZ = Math.max(maxZ, Math.max(z0, z1));
            traceCells(x0, z0, x1, z1, cells);
        }

        if (cells.isEmpty()) {
            return new double[0];
        }

        // Flood-fill outside the padded bounding box so interior cells of a closed loop are filled.
        int padMinX = minX - 1;
        int padMaxX = maxX + 1;
        int padMinZ = minZ - 1;
        int padMaxZ = maxZ + 1;
        int bw = padMaxX - padMinX + 1;
        int bh = padMaxZ - padMinZ + 1;

        Set<Long> filled;
        if ((long) bw * bh <= MAX_FLOOD_CELLS) {
            boolean[] outside = new boolean[bw * bh];
            Deque<Integer> q = new ArrayDeque<>();
            outside[0] = true;
            q.add(0);
            int[] dx = {1, -1, 0, 0};
            int[] dz = {0, 0, 1, -1};
            while (!q.isEmpty()) {
                int idx = q.poll();
                int lx = idx % bw;
                int lz = idx / bw;
                for (int d = 0; d < 4; d++) {
                    int nx = lx + dx[d];
                    int nz = lz + dz[d];
                    if (nx < 0 || nx >= bw || nz < 0 || nz >= bh) {
                        continue;
                    }
                    int nIdx = nz * bw + nx;
                    if (outside[nIdx]) {
                        continue;
                    }
                    if (!cells.contains(key(padMinX + nx, padMinZ + nz))) {
                        outside[nIdx] = true;
                        q.add(nIdx);
                    }
                }
            }
            filled = new HashSet<>(cells);
            for (int lz = 1; lz < bh - 1; lz++) {
                for (int lx = 1; lx < bw - 1; lx++) {
                    if (!outside[lz * bw + lx]) {
                        filled.add(key(padMinX + lx, padMinZ + lz));
                    }
                }
            }
        } else {
            filled = cells;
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

    private static void traceCells(int x0, int z0, int x1, int z1, Set<Long> out) {
        int dx = Math.abs(x1 - x0);
        int dz = Math.abs(z1 - z0);
        int sx = x0 < x1 ? 1 : -1;
        int sz = z0 < z1 ? 1 : -1;
        int err = dx - dz;
        int cx = x0;
        int cz = z0;
        while (true) {
            out.add(key(cx, cz));
            if (cx == x1 && cz == z1) {
                break;
            }
            int e2 = 2 * err;
            if (e2 > -dz && e2 < dx) {
                // Step cardinally through a shared neighbor so diagonal strokes stay 4-connected.
                out.add(key(cx + sx, cz));
            }
            if (e2 > -dz) {
                err -= dz;
                cx += sx;
            }
            if (e2 < dx) {
                err += dx;
                cz += sz;
            }
        }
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
