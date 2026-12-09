package org.webtrade.atlasmapextended.mixin.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Exposes the tinted blit that 26.4 no longer offers publicly. */
@Mixin(GuiGraphicsExtractor.class)
public interface GuiGraphicsExtractorAccessor {

    @Invoker("innerBlit")
    void atlasmapextended$innerBlit(GuiPipeline pipeline, Identifier texture,
                                    int x0, int y0, int x1, int y1,
                                    float u0, float u1, float v0, float v1, int color);
}
