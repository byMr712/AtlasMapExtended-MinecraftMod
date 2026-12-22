package org.webtrade.atlasmapextended.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** A 256x256 block region of the map, one pixel per block, backed by a GPU texture. */
public class MapTile {
    public static final int SIZE = 256;
    public static final int SHIFT = 8;

    public final int rx;
    public final int rz;
    public final ResourceLocation id;
    private final DynamicTexture texture;
    boolean textureDirty;
    volatile boolean diskDirty;
    volatile long lastUsed = System.currentTimeMillis();

    MapTile(String key, int rx, int rz, NativeImage image) {
        this.rx = rx;
        this.rz = rz;
        this.id = ResourceLocation.fromNamespaceAndPath("atlasmapextended", "tile/" + key + "/" + rx + "_" + rz);
        this.texture = new DynamicTexture(image);
        Minecraft.getInstance().getTextureManager().register(id, texture);
    }

    public synchronized void setPixel(int x, int z, int argb) {
        NativeImage img = texture.getPixels();
        int abgr = swap(argb);
        if (img != null && img.getPixelRGBA(x, z) != abgr) {
            img.setPixelRGBA(x, z, abgr);
            textureDirty = true;
            diskDirty = true;
        }
    }

    public synchronized int getPixel(int x, int z) {
        NativeImage img = texture.getPixels();
        return img == null ? 0 : swap(img.getPixelRGBA(x, z));
    }

    /** NativeImage's RGBA accessors use ABGR on 1.21-1.21.1; our palette is ARGB. */
    private static int swap(int color) {
        return (color & 0xFF00) | (color & 0xFF) << 16 | (color >> 16) & 0xFF | color & 0xFF000000;
    }

    public void touch() {
        lastUsed = System.currentTimeMillis();
    }

    synchronized void upload() {
        if (textureDirty) {
            texture.upload();
            textureDirty = false;
        }
    }

    /** Copies the pixels so that they can be written to disk off-thread. */
    synchronized NativeImage snapshot() {
        NativeImage src = texture.getPixels();
        if (src == null) {
            return null;
        }
        NativeImage copy = new NativeImage(SIZE, SIZE, false);
        copy.copyFrom(src);
        return copy;
    }

    synchronized void release() {
        Minecraft.getInstance().getTextureManager().release(id);
    }
}
