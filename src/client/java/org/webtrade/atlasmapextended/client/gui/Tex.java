package org.webtrade.atlasmapextended.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.resources.Identifier;
import org.webtrade.atlasmapextended.mixin.client.GuiGraphicsExtractorAccessor;

/** Blit helpers for dynamically registered textures, with the old ARGB tint support. */
public final class Tex {
    private Tex() {
    }

    public static void blit(GuiGraphicsExtractor g, Identifier id,
                            int x, int y, int u, int v, int w, int h,
                            int uw, int vh, int tw, int th) {
        blit(g, id, x, y, u, v, w, h, uw, vh, tw, th, 0xFFFFFFFF);
    }

    /**
     * Matches the pre-26.4 {@code blit(pipeline, id, x, y, u, v, w, h, uw, vh, tw, th, color)}
     * signature; u/v and tile sizes are in texture pixels.
     */
    public static void blit(GuiGraphicsExtractor g, Identifier id,
                            int x, int y, int u, int v, int w, int h,
                            int uw, int vh, int tw, int th, int color) {
        if (tw == 0 || th == 0) {
            return;
        }
        float u0 = (float) u / tw;
        float u1 = (float) (u + uw) / tw;
        float v0 = (float) v / th;
        float v1 = (float) (v + vh) / th;
        ((GuiGraphicsExtractorAccessor) g).atlasmapextended$innerBlit(
                GuiPipeline.TEXTURED, id, x, x + w, y, y + h, u0, u1, v0, v1, color);
    }
}
