package org.webtrade.atlasmapextended.client.gui;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import org.joml.Matrix3x2fStack;
import org.webtrade.atlasmapextended.client.data.ModConfig;
import org.webtrade.atlasmapextended.client.map.MapManager;
import org.webtrade.atlasmapextended.client.map.MapSession;

/** The papyrus minimap in a corner of the HUD. North is always up. */
public class MinimapHud {
    private final MapView view = new MapView();

    public void render(GuiGraphicsExtractor g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        ModConfig cfg = ModConfig.get();
        MapSession session = MapManager.live();
        LocalPlayer p = mc.player;
        if (!cfg.minimapEnabled || session == null || p == null || mc.level == null
                || mc.gui.screen() instanceof MapScreen || mc.gui.hud.isHidden()) {
            return;
        }
        String dim = mc.level.dimension().identifier().toString();
        float pt = delta.getGameTimeDeltaPartialTick(true);
        double px = p.xo + (p.getX() - p.xo) * pt;
        double pz = p.zo + (p.getZ() - p.zo) * pt;

        int size = cfg.minimapSize();
        String coords = p.getBlockX() + ", " + p.getBlockY() + ", " + p.getBlockZ();
        float textScale = 1f;
        if (cfg.minimapCoords) {
            int tw = mc.font.width(coords);
            textScale = Math.min(1f, (size - 2) / (float) Math.max(1, tw));
        }
        int textH = cfg.minimapCoords ? Math.max(6, Math.round(8 * textScale) + 5) : 0;
        int margin = 8;
        int sw = g.guiWidth();
        int sh = g.guiHeight();
        boolean right = cfg.minimapCorner == 0 || cfg.minimapCorner == 2;
        boolean top = cfg.minimapCorner < 2;
        int x = right ? sw - size - margin : margin;
        int y = top ? margin : sh - size - margin - textH;
        if (top && right && !p.getActiveEffects().isEmpty()) {
            y += 26;
        }

        Paper.panel(g, x - 4, y - 4, size + 8, size + 8 + textH);
        view.setRect(x, y, size, size);
        view.cx = px;
        view.cz = pz;
        view.zoom = cfg.minimapZoom();
        MapView.newFrame();

        g.enableScissor(x, y, x + size, y + size);
        view.drawBackground(g);
        view.drawTiles(g, session.layer(dim));
        if (cfg.drawingsVisible) {
            view.drawStrokes(g, session.strokes(dim), 0.75f);
        }
        view.drawRegions(g, mc.font, session.regions(dim), dim, false, null);
        if (cfg.minimapRulers) {
            view.drawSavedRulers(g, mc.font, session.rulers(dim), dim, null, 0.75f, false);
        }
        if (cfg.minimapMarkers && cfg.markersVisible) {
            view.drawMarkers(g, mc.font, session.markers, dim, 10, false, null, null, true);
        }
        g.disableScissor();
        g.outline(x - 1, y - 1, size + 2, size + 2, Paper.INK_SOFT);
        view.drawPlayer(g, px, pz, p.getYRot(), 12);

        // north marker
        int nx = x + size / 2;
        g.fill(nx - 5, y - 6, nx + 5, y + 4, Paper.INK);
        g.fill(nx - 4, y - 5, nx + 4, y + 3, Paper.CREAM);
        g.text(mc.font, "N", nx - 2, y - 4, Paper.RED, false);

        if (cfg.minimapCoords) {
            float tw = mc.font.width(coords) * textScale;
            float tx = x + (size - tw) / 2f;
            float ty = y + size + 3;
            Matrix3x2fStack pose = g.pose();
            pose.pushMatrix();
            pose.scale(textScale, textScale);
            g.text(mc.font, coords, (int) (tx / textScale), (int) (ty / textScale), Paper.INK, false);
            pose.popMatrix();
        }
    }
}
