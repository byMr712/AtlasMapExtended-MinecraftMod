package org.webtrade.atlasmapextended.client.data;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A saved ruler polyline on the map. Points are world x/z pairs. */
public class SavedRuler {
    public String id = UUID.randomUUID().toString();
    public String name = "";
    public String description = "";
    public int color = 0xFF9C3B2A;
    public String dim = "minecraft:overworld";
    public double[] pts = new double[0];
    public boolean hidden;
    public long created = System.currentTimeMillis();
    public List<String> screenshots = new ArrayList<>();
    public Map<String, List<Stroke>> shotDrawings = new HashMap<>();

    public int pointCount() {
        return pts.length / 2;
    }

    public double length() {
        double total = 0;
        for (int i = 2; i < pts.length; i += 2) {
            total += Math.hypot(pts[i] - pts[i - 2], pts[i + 1] - pts[i - 1]);
        }
        return total;
    }

    public double startX() {
        return pts.length >= 2 ? pts[0] : 0;
    }

    public double startZ() {
        return pts.length >= 2 ? pts[1] : 0;
    }

    public double endX() {
        return pts.length >= 2 ? pts[pts.length - 2] : 0;
    }

    public double endZ() {
        return pts.length >= 2 ? pts[pts.length - 1] : 0;
    }

    public SavedRuler copy() {
        SavedRuler r = new SavedRuler();
        r.id = id;
        r.name = name;
        r.description = description;
        r.color = color;
        r.dim = dim;
        r.pts = pts.clone();
        r.hidden = hidden;
        r.created = created;
        r.screenshots = new ArrayList<>(screenshots);
        r.shotDrawings = new HashMap<>();
        shotDrawings.forEach((k, v) -> r.shotDrawings.put(k, new ArrayList<>(v)));
        return r;
    }

    public void apply(SavedRuler other) {
        name = other.name;
        description = other.description;
        color = other.color;
        dim = other.dim;
        pts = other.pts.clone();
        hidden = other.hidden;
        screenshots = new ArrayList<>(other.screenshots);
        shotDrawings = new HashMap<>();
        other.shotDrawings.forEach((k, v) -> shotDrawings.put(k, new ArrayList<>(v)));
    }
}
