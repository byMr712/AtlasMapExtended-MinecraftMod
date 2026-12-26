package org.webtrade.atlasmapextended.client;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.webtrade.atlasmapextended.client.data.Marker;
import org.webtrade.atlasmapextended.client.data.ModConfig;
import org.webtrade.atlasmapextended.client.data.Storage;
import org.webtrade.atlasmapextended.client.framed3d.FramedMapCache;
import org.webtrade.atlasmapextended.client.framed3d.FramedMapDebug;
import org.webtrade.atlasmapextended.client.gui.ImageCache;
import org.webtrade.atlasmapextended.client.gui.MapScreen;
import org.webtrade.atlasmapextended.client.gui.MinimapHud;
import org.webtrade.atlasmapextended.client.gui.Paper;
import org.webtrade.atlasmapextended.client.gui.RegionToast;
import org.webtrade.atlasmapextended.client.gui.SettingsScreen;
import org.webtrade.atlasmapextended.client.gui.T;
import org.webtrade.atlasmapextended.client.gui.Theme;
import org.webtrade.atlasmapextended.client.gui.TitleButton;
import org.webtrade.atlasmapextended.client.gui.WorldsScreen;
import org.webtrade.atlasmapextended.client.map.MapLocationResolver;
import org.webtrade.atlasmapextended.client.map.MapManager;
import org.webtrade.atlasmapextended.client.map.MapSession;
import org.webtrade.atlasmapextended.mixin.client.ScreenAccessor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Loader-agnostic client logic. Both the Fabric entrypoint and the NeoForge entrypoint
 * call {@link #init()}; all game hooks are implemented as vanilla mixins, so no Fabric API
 * or NeoForge event bus is required here.
 */
public final class AtlasMapExtendedCommon {

    private static final MinimapHud MINIMAP = new MinimapHud();
    private static boolean themeLoaded;
    private static boolean deathMarkerHandled;
    private static Marker pendingShotMarker;
    private static MapSession pendingShotSession;
    private static Set<String> pendingShotExisting = Set.of();
    private static int pendingShotTicks;
    private static long pendingShotSize = -1L;
    private static int heldMapTick;
    private static boolean loggedConfig;

    private AtlasMapExtendedCommon() {
    }

    public static void init() {
        // Intentionally empty: the mixins do all hooking on both loaders.
    }

    public static void onTick(Minecraft mc) {
        ModConfig.tickFirstRunGuiScale();
        loadTheme();
        if (!loggedConfig) {
            loggedConfig = true;
            ModConfig cfg = ModConfig.get();
            FramedMapDebug.log("debug build active={} config framedMaps3D={} startY={} theme={}",
                    FramedMapDebug.ENABLED, cfg.framedMaps3D, cfg.framedMapsStartY, cfg.theme);
            MapSession live = MapManager.live();
            Storage.migrateDeathScreenshots(mc.gameDirectory.toPath(), cfg, live != null ? live.markers : null);
        }
        MapManager.tick(mc);
        FramedMapCache.tick(mc.level);
        if (++heldMapTick % 20 == 0) {
            prepareHeldMaps(mc);
        }
        tickDeathMarker(mc);
        tickPendingDeathScreenshot(mc);
        RegionToast.tick();
        if (ModKeys.OPEN_MAP == null) {
            return;
        }
        ModConfig cfg = ModConfig.get();
        while (ModKeys.OPEN_MAP.consumeClick()) {
            if (mc.gui.screen() == null) {
                MapScreen.openLive(mc);
            }
        }
        while (ModKeys.MARKER_LIST.consumeClick()) {
            if (mc.gui.screen() == null) {
                MapScreen s = MapScreen.openLive(mc);
                if (s != null) {
                    s.openMarkerList();
                }
            }
        }
        while (ModKeys.NEW_MARKER.consumeClick()) {
            if (mc.gui.screen() == null) {
                MapScreen s = MapScreen.openLive(mc);
                if (s != null) {
                    s.newMarkerAtPlayer();
                }
            }
        }
        while (ModKeys.TOGGLE_MINIMAP.consumeClick()) {
            cfg.minimapEnabled = !cfg.minimapEnabled;
            cfg.save();
        }
        while (ModKeys.MINIMAP_ZOOM_IN.consumeClick()) {
            cfg.minimapZoomIndex = Math.min(ModConfig.MINIMAP_ZOOMS.length - 1, cfg.minimapZoomIndex + 1);
            cfg.save();
        }
        while (ModKeys.MINIMAP_ZOOM_OUT.consumeClick()) {
            cfg.minimapZoomIndex = Math.max(0, cfg.minimapZoomIndex - 1);
            cfg.save();
        }
        while (ModKeys.MINIMAP_ZOOM_TOGGLE.consumeClick()) {
            cfg.minimapZoomIndex = (cfg.minimapZoomIndex + 1) % ModConfig.MINIMAP_ZOOMS.length;
            cfg.save();
        }
        // in-map shortcuts are handled by the map screen itself
        ModKeys.RULER.consumeClick();
        ModKeys.EDITOR.consumeClick();
        ModKeys.TOGGLE_DRAWINGS.consumeClick();
    }

    /** Samples carried maps while their chunks are loaded, so framed 3D works later. */
    private static void prepareHeldMaps(Minecraft mc) {
        if (!ModConfig.get().framedMaps3D || mc.level == null || mc.player == null) {
            return;
        }
        ClientLevel level = mc.level;
        for (ItemStack stack : mc.player.getInventory().getNonEquipmentItems()) {
            prepareHeldMap(level, stack);
        }
        prepareHeldMap(level, mc.player.getOffhandItem());
    }

    private static void prepareHeldMap(ClientLevel level, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        MapId mapId = stack.get(DataComponents.MAP_ID);
        if (mapId == null) {
            return;
        }
        MapItemSavedData data = level.getMapData(mapId);
        if (data != null) {
            MapLocationResolver.resolve(level, mapId, data, null);
            FramedMapCache.prepareHeld(level, mapId, data);
        }
    }

    /** Creates a red skull marker on the player's death, honouring the death-marker limit. */
    private static void tickDeathMarker(Minecraft mc) {
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null || !p.isDeadOrDying()) {
            deathMarkerHandled = false;
            return;
        }
        if (deathMarkerHandled) {
            return;
        }
        deathMarkerHandled = true;
        ModConfig cfg = ModConfig.get();
        int limit = cfg.deathMarkers;
        if (limit == 0) {
            return;
        }
        int max = switch (limit) {
            case 1 -> 1;
            case 2 -> 5;
            case 3 -> 10;
            default -> Integer.MAX_VALUE;
        };
        MapSession session = MapManager.live();
        if (session == null) {
            return;
        }
        Marker m = new Marker();
        m.icon = "skull";
        m.death = true;
        m.deathEpoch = cfg.deathEpoch;
        m.color = 0xFFC62828;
        m.name = T.s("marker.death");
        m.description = T.s("marker.death_desc", p.getBlockX(), p.getBlockY(), p.getBlockZ());
        m.dim = mc.level.dimension().identifier().toString();
        m.x = p.getBlockX();
        m.y = p.getBlockY();
        m.z = p.getBlockZ();
        m.created = System.currentTimeMillis();
        session.markers.add(m);
        if (limit < 4) {
            int count = 0;
            for (Marker x : session.markers) {
                if (x.death && x.deathEpoch == cfg.deathEpoch) {
                    count++;
                }
            }
            while (count > max) {
                Marker oldest = null;
                for (Marker x : session.markers) {
                    if (x.death && x.deathEpoch == cfg.deathEpoch && x != m
                            && (oldest == null || x.created < oldest.created)) {
                        oldest = x;
                    }
                }
                if (oldest == null) {
                    break;
                }
                session.markers.remove(oldest);
                Storage.deleteDeathMarkerScreenshots(session.screenshotsDir(), Storage.deathScreenshotsDir(), oldest);
                count--;
            }
        }
        session.saveMarkers();
        captureDeathScreenshot(mc, session, m);
    }
    /** Asks vanilla for a screenshot of the death spot and attaches it to the death marker. */
    private static void captureDeathScreenshot(Minecraft mc, MapSession session, Marker marker) {
        pendingShotMarker = marker;
        pendingShotSession = session;
        pendingShotExisting = existingScreenshots(mc.gameDirectory.toPath().resolve("screenshots"));
        pendingShotTicks = 60;
        pendingShotSize = -1L;
        try {
            Screenshot.grab(mc.gameDirectory, mc.gameRenderer.mainRenderTarget(), ignored -> {});
        } catch (Throwable t) {
            pendingShotMarker = null;
            pendingShotSession = null;
            pendingShotExisting = Set.of();
            pendingShotTicks = 0;
            pendingShotSize = -1L;
            Storage.LOG.warn("Failed to capture the death screenshot", t);
        }
    }

    private static void tickPendingDeathScreenshot(Minecraft mc) {
        if (pendingShotMarker == null) {
            return;
        }
        if (pendingShotSession == null || MapManager.live() != pendingShotSession || pendingShotTicks-- <= 0) {
            pendingShotMarker = null;
            pendingShotSession = null;
            pendingShotExisting = Set.of();
            pendingShotSize = -1L;
            return;
        }
        Path dir = mc.gameDirectory.toPath().resolve("screenshots");
        Path shot = newestNewScreenshot(dir, pendingShotExisting);
        if (shot == null) {
            return;
        }
        long size;
        try {
            size = Files.size(shot);
        } catch (Exception e) {
            return;
        }
        // Vanilla creates the PNG file before writing it asynchronously; wait until its size settles.
        if (size <= 8L || size != pendingShotSize) {
            pendingShotSize = size;
            return;
        }
        Marker marker = pendingShotMarker;
        MapSession session = pendingShotSession;
        pendingShotMarker = null;
        pendingShotSession = null;
        pendingShotExisting = Set.of();
        pendingShotSize = -1L;
        ImageCache.importDeathImage(shot, Storage.deathScreenshotsDir(mc.gameDirectory.toPath())).thenAcceptAsync(name -> {
            if (name != null && MapManager.live() == session) {
                marker.screenshots.add(name);
                session.saveMarkers();
            }
        }, mc);
    }

    private static Set<String> existingScreenshots(Path dir) {
        Set<String> names = new HashSet<>();
        try (Stream<Path> files = Files.list(dir)) {
            files.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".png"))
                    .forEach(names::add);
        } catch (Exception ignored) {
        }
        return names;
    }

    private static Path newestNewScreenshot(Path dir, Set<String> before) {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> {
                        String n = p.getFileName().toString();
                        return n.endsWith(".png") && !before.contains(n);
                    })
                    .max(Comparator.comparingLong(p -> p.toFile().lastModified()))
                    .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }
    /** Applies the saved UI design once the game directory (and so the config) is available. */
    public static void loadTheme() {
        if (!themeLoaded) {
            themeLoaded = true;
            Paper.apply(Theme.byId(ModConfig.get().theme));
        }
    }

    public static void renderMinimap(GuiGraphicsExtractor g, DeltaTracker delta) {
        MINIMAP.render(g, delta);
        RegionToast.render(g, Minecraft.getInstance().font);
    }

    public static void addAtlasButton(Screen screen) {
        loadTheme();
        List<AbstractWidget> widgets = new ArrayList<>();
        for (GuiEventListener listener : screen.children()) {
            if (listener instanceof AbstractWidget widget) {
                widgets.add(widget);
            }
        }
        AbstractWidget anchor = null;
        for (AbstractWidget w : widgets) {
            if (w.getWidth() >= 150 && (anchor == null || w.getY() < anchor.getY())) {
                anchor = w;
            }
        }
        int x = anchor != null ? anchor.getX() + anchor.getWidth() + 4 : screen.width / 2 + 104;
        int y = anchor != null ? anchor.getY() : 100;
        int step = 24;
        if (overlaps(widgets, x, y) || overlaps(widgets, x + step, y)) {
            x = anchor != null ? anchor.getX() - 24 : screen.width / 2 - 124;
            step = -24;
        }
        Minecraft mc = Minecraft.getInstance();
        ScreenAccessor accessor = (ScreenAccessor) screen;
        accessor.atlasmapextended$addRenderableWidget(new TitleButton(x, y, "map", T.tr("atlas.button"),
                () -> mc.gui.setScreen(new WorldsScreen(screen))));
        accessor.atlasmapextended$addRenderableWidget(new TitleButton(x + step, y, "gear", T.tr("tool.settings"),
                () -> mc.gui.setScreen(new SettingsScreen(screen))));
    }

    private static boolean overlaps(List<AbstractWidget> widgets, int x, int y) {
        for (AbstractWidget w : widgets) {
            if (x < w.getX() + w.getWidth() && x + 20 > w.getX() && y < w.getY() + w.getHeight() && y + 20 > w.getY()) {
                return true;
            }
        }
        return false;
    }
}
