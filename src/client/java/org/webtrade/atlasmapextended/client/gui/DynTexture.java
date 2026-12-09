package org.webtrade.atlasmapextended.client.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;

/**
 * An in-memory RGBA texture that can be repainted and uploaded, replacing the
 * removed {@code DynamicTexture}. It is also registered with the texture manager
 * so vanilla map rendering can keep referencing it by id.
 */
public final class DynTexture {
    public final Identifier id;
    private final NativeImage image;
    private final TextureResources resources;
    private boolean closed;

    public DynTexture(Identifier id, String label, NativeImage image, boolean smooth) {
        this.id = id;
        this.image = image;
        GpuSampler sampler = RenderSystem.getSamplerCache()
                .getClampToEdge(smooth ? FilterMode.LINEAR : FilterMode.NEAREST);
        this.resources = TextureResources.from2dImage(() -> label, image, sampler);
        Minecraft.getInstance().getTextureManager()
                .registerProvider(id, new ExternalTextureProvider(resources));
    }

    public NativeImage getPixels() {
        return closed ? null : image;
    }

    public TextureHandle handle() {
        return resources;
    }

    /** Uploads the current pixel buffer to the GPU. */
    public void upload() {
        if (closed) {
            return;
        }
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        image.writeToGpuTexture(encoder, resources.texture());
        encoder.submit();
    }

    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Minecraft.getInstance().getTextureManager().release(id);
        resources.close();
        image.close();
    }
}
