package org.webtrade.atlasmapextended.test;

import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import org.webtrade.atlasmapextended.client.data.Marker;
import org.webtrade.atlasmapextended.client.data.ModConfig;
import org.webtrade.atlasmapextended.client.data.Region;
import org.webtrade.atlasmapextended.client.data.Storage;
import org.webtrade.atlasmapextended.client.data.Stroke;
import org.webtrade.atlasmapextended.client.data.WorldMeta;
import org.webtrade.atlasmapextended.client.gui.ImageCache;
import org.webtrade.atlasmapextended.client.gui.MapView;
import org.webtrade.atlasmapextended.client.gui.Paper;
import org.webtrade.atlasmapextended.client.gui.T;
import org.webtrade.atlasmapextended.client.gui.Theme;
import org.webtrade.atlasmapextended.client.map.MapLayer;
import org.webtrade.atlasmapextended.client.map.MapManager;
import org.webtrade.atlasmapextended.client.map.MapSession;
import org.webtrade.atlasmapextended.client.map.MapTile;
import org.webtrade.atlasmapextended.client.map.WaypointShare;
import org.webtrade.atlasmapextended.client.map.HeldMapTextures;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import java.util.Arrays;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Functional checks for the mod's data layer, storage, map session and image pipeline. */
public class MapMechanicsTest implements FabricClientGameTest {
    private int checks;

    @Override
    public void runTest(ClientGameTestContext ctx) {
        ctx.runOnClient(mc -> {
            storage();
            markerCopy();
            strokePoints();
            regions();
            themes();
            translations();
            viewTransforms();
            configPersistence();
            waypointShare();
            mapArtDetection();
            deathScreenshotsMigrationAndFallback();
        });

        try (TestSingleplayerContext sp = ctx.worldBuilder()
                .setUseConsistentSettings(false)
                .adjustSettings(s -> s.setAllowCommands(true))
                .create()) {
            ctx.waitTicks(400);
            ctx.runOnClient(mc -> liveMap());
            ctx.runOnClient(mc -> persistence());
            ctx.runOnClient(mc -> screenshots());
            deathScreenshotInSubfolder(ctx, sp);
        }

        System.out.println("[AtlasMapExtended mechanics] " + checks + " checks passed");
    }

    private void deathScreenshotsMigrationAndFallback() {
        check(Storage.isDeathScreenshotName("death_2026-12-26.png"), "isDeathScreenshotName matches lowercase");
        check(Storage.isDeathScreenshotName("DEATH_TEST.PNG"), "isDeathScreenshotName matches uppercase");
        check(!Storage.isDeathScreenshotName("2026-12-26_12.00.00.png"), "isDeathScreenshotName ignores normal shot");

        String notFound = T.s("shots.not_found");
        check(notFound != null && !notFound.isBlank() && !notFound.contains("shots.not_found"),
                "shots.not_found translation present: " + notFound);

        Path missing = Storage.deathScreenshotsDir().resolve("does_not_exist_12345.png");
        ImageCache.Entry miss = ImageCache.get(missing, true);
        check(miss.failed, "missing screenshot immediately marked failed");

        Path tmp = null;
        try {
            tmp = Files.createTempDirectory("atlasmap_death_mig_");
            Path shots = tmp.resolve("screenshots");
            Path deathDir = Storage.deathScreenshotsDir(tmp);
            Path worldDir = tmp.resolve("atlasmapextended").resolve("worlds").resolve("w1");
            Files.createDirectories(shots);
            Files.createDirectories(worldDir);

            Path linked = shots.resolve("death_linked.png");
            Path orphan = shots.resolve("death_orphan.png");
            Path normal = shots.resolve("normal.png");
            Files.write(linked, new byte[]{1, 2, 3, 4});
            Files.write(orphan, new byte[]{5, 6, 7, 8});
            Files.write(normal, new byte[]{9, 10, 11, 12});

            Marker dm = new Marker();
            dm.death = true;
            dm.screenshots.add("death_linked.png");
            Storage.writeJson(worldDir.resolve("markers.json"), List.of(dm));

            ModConfig realCfg = ModConfig.get();
            boolean origMigrated = realCfg.deathScreenshotsMigrated;
            try {
                realCfg.deathScreenshotsMigrated = false;
                Storage.migrateDeathScreenshots(tmp, realCfg, null);
                check(realCfg.deathScreenshotsMigrated, "migration flag set");
                check(!Files.exists(linked), "linked death shot moved out of root screenshots");
                check(Files.exists(deathDir.resolve("death_linked.png")), "linked death shot moved into Deaths subfolder");
                check(!Files.exists(orphan), "orphaned death shot deleted");
                check(Files.exists(normal), "normal screenshot untouched");

                // Second run must be a no-op
                Path second = shots.resolve("death_second_run.png");
                Files.write(second, new byte[]{1});
                Storage.migrateDeathScreenshots(tmp, realCfg, null);
                check(Files.exists(second), "migration runs only once");

                // Deletion cleanup removes file from both world shots and Deaths subfolder
                Path worldShots = worldDir.resolve("screenshots");
                Files.createDirectories(worldShots);
                Files.write(worldShots.resolve("death_linked.png"), new byte[]{1, 2});
                Storage.deleteDeathFilesNow(worldShots, deathDir, List.of("death_linked.png"));
                check(!Files.exists(deathDir.resolve("death_linked.png")), "death shot deleted from Deaths subfolder");
                check(!Files.exists(worldShots.resolve("death_linked.png")), "death shot deleted from world screenshots");
            } finally {
                realCfg.deathScreenshotsMigrated = origMigrated;
                realCfg.save();
            }
        } catch (Exception e) {
            throw new AssertionError("deathScreenshotsMigrationAndFallback failed", e);
        } finally {
            if (tmp != null) {
                Storage.deleteRecursive(tmp);
            }
        }
    }

    private void deathScreenshotInSubfolder(ClientGameTestContext ctx, TestSingleplayerContext sp) {
        int[] before = new int[1];
        int[] origLimit = new int[1];
        ctx.runOnClient(mc -> {
            ModConfig cfg = ModConfig.get();
            origLimit[0] = cfg.deathMarkers;
            cfg.deathMarkers = 2;
            MapSession s = MapManager.live();
            check(s != null, "live session before death");
            before[0] = (int) s.markers.stream().filter(m -> m.death).count();
        });
        sp.getServer().runCommand("gamemode survival @a");
        ctx.waitTicks(5);
        sp.getServer().runCommand("kill @a");

        Marker[] created = new Marker[1];
        for (int i = 0; i < 20; i++) {
            ctx.waitTicks(5);
            boolean done = ctx.computeOnClient(mc -> {
                MapSession s = MapManager.live();
                if (s == null) {
                    return false;
                }
                List<Marker> deaths = s.markers.stream().filter(m -> m.death).toList();
                if (deaths.size() <= before[0]) {
                    return false;
                }
                Marker latest = deaths.get(deaths.size() - 1);
                created[0] = latest;
                return !latest.screenshots.isEmpty();
            });
            if (done) {
                break;
            }
        }

        ctx.runOnClient(mc -> {
            ModConfig.get().deathMarkers = origLimit[0];
            MapSession s = MapManager.live();
            check(created[0] != null, "death marker created on kill");
            check(!created[0].screenshots.isEmpty(), "death marker has screenshot attached");
            String fileName = created[0].screenshots.get(0);
            Path expectedInSub = Storage.deathScreenshotsDir().resolve(fileName);
            Path rootCopy = mc.gameDirectory.toPath().resolve("screenshots").resolve(fileName);
            check(Files.exists(expectedInSub), "death screenshot saved in Deaths subfolder: " + expectedInSub);
            check(!Files.exists(rootCopy), "death screenshot not left in root screenshots folder");
            check(s.screenshot(fileName).equals(expectedInSub.toAbsolutePath().normalize()),
                    "MapSession.screenshot resolves death screenshot from Deaths subfolder");
            // Cleanup deletes both the marker and its file
            s.markers.remove(created[0]);
            Storage.deleteDeathFilesNow(s.screenshotsDir(), Storage.deathScreenshotsDir(), List.of(fileName));
            check(!Files.exists(expectedInSub), "death screenshot deleted when marker removed");
            s.saveMarkers();
        });
        sp.getServer().runCommand("gamemode creative @a");
    }

    private void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError("[AtlasMapExtended mechanics] " + message);
        }
    }

    private static void flushIo() {
        try {
            Storage.IO.submit(() -> {
            }).get(15, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("IO flush failed", e);
        }
    }

    private void storage() {
        check("my_world".equals(Storage.sanitize("My World")), "sanitize(My World)");
        check(Storage.sanitize("Привет").contains("привет"), "sanitize keeps Cyrillic");
        check(Storage.asciiId("minecraft:overworld").matches("[a-z0-9._-]+_[0-9a-f]+"), "asciiId format");
        check(Storage.dimFolder("minecraft:overworld").equals(Storage.sanitize("minecraft_overworld")), "dimFolder");

        Path dir = Storage.worldDir("test_mechanics");
        Path file = dir.resolve("roundtrip.json");
        Marker m = new Marker();
        m.name = "Roundtrip";
        m.x = 12;
        m.y = 70;
        m.z = -34;
        m.icon = "house";
        m.description = "hello";
        Storage.writeJson(file, m);
        Marker read = Storage.readJson(file, Marker.class, null);
        check(read != null, "json read back");
        check("Roundtrip".equals(read.name), "json name");
        check(read.x == 12 && read.y == 70 && read.z == -34, "json coordinates");
        check("house".equals(read.icon), "json icon");
        Storage.deleteRecursive(dir);
        check(!Files.exists(dir), "test world cleanup");
    }

    private void markerCopy() {
        Marker a = new Marker();
        a.name = "A";
        a.screenshots.add("1.png");
        a.drawingsFor("1.png").add(new Stroke(Stroke.LINE, 0xFF112233, 2, new double[]{1, 2, 3, 4}));
        Marker b = a.copy();
        check(a.id.equals(b.id), "copy id");
        check(!(a.screenshots == b.screenshots), "copy screenshots list");
        check(b.screenshots.contains("1.png"), "copy screenshot value");
        check(b.drawingsFor("1.png").size() == 1, "copy drawings");
        b.screenshots.add("2.png");
        check(!a.screenshots.contains("2.png"), "copy is deep");
        a.apply(b);
        check(a.screenshots.contains("2.png"), "apply screenshots");
    }

    private void strokePoints() {
        Stroke s = new Stroke();
        check(s.pointCount() == 0, "stroke starts empty");
        s.addPoint(1, 2);
        s.addPoint(3, 4);
        check(s.pointCount() == 2, "stroke point count");
        check(s.pts[0] == 1 && s.pts[1] == 2 && s.pts[2] == 3 && s.pts[3] == 4, "stroke points");
        check(Stroke.PEN.equals("pen") && Stroke.LINE.equals("line") && Stroke.RECT.equals("rect") && Stroke.CIRCLE.equals("circle"), "stroke types");
    }

    private void themes() {
        check(Theme.ALL.size() == 8, "eight themes");
        Set<String> ids = new HashSet<>();
        for (Theme t : Theme.ALL) {
            check(ids.add(t.id()), "unique theme id " + t.id());
        }
        check(Theme.byId("modern_dark").id().equals("modern_dark"), "theme by id");
        check(Theme.byId("missing").id().equals("papyrus"), "unknown theme fallback");
        check(Theme.PAPYRUS.ink() == 0xFF3A2616, "papyrus ink");
    }

    private void translations() {
        check(T.MARKER_ICONS.size() >= 100, "icon catalog");
        check(!T.searchIcons("cave").isEmpty(), "search cave");
        check(!T.searchIcons("дом").isEmpty(), "search дом");
        check(!T.iconName("house").isEmpty(), "icon name");
        check(!T.dimName("minecraft:overworld").isEmpty(), "dimension name");
        String key = T.tr("atlas.button").getString();
        check(!key.isEmpty() && !key.equals("atlasmapextended.atlas.button"), "translation loaded");
    }

    private void viewTransforms() {
        MapView v = new MapView();
        v.setRect(0, 0, 100, 100);
        v.cx = 0;
        v.cz = 0;
        v.zoom = 1;
        check(v.sx(0) == 50f && v.sy(0) == 50f, "view centre");
        check(v.wx(50) == 0 && v.wz(50) == 0, "view world to screen");
        v.zoomAt(50, 50, 2f);
        check(v.zoom == 2f, "view zoomAt");
        check(Math.abs(v.wx(50)) < 0.0001 && Math.abs(v.wz(50)) < 0.0001, "view zoom anchor");
        check(v.contains(50, 50) && !v.contains(-1, -1), "view contains");
    }

    private void configPersistence() {
        ModConfig cfg = ModConfig.get();
        String theme = cfg.theme;
        boolean minimap = cfg.minimapEnabled;
        int size = cfg.minimapSizeIndex;
        int zoom = cfg.minimapZoomIndex;
        int corner = cfg.minimapCorner;
        boolean teleport = cfg.teleport;
        int sort = cfg.markerSort;

        cfg.theme = "stone";
        cfg.minimapEnabled = false;
        cfg.minimapSizeIndex = 99;
        cfg.minimapZoomIndex = -1;
        cfg.minimapCorner = 9;
        cfg.teleport = true;
        cfg.markerSort = 2;
        cfg.save();

        Path file = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("atlasmapextended.json");
        ModConfig loaded = Storage.readJson(file, ModConfig.class, null);
        check(loaded != null, "config read back");
        check("stone".equals(loaded.theme), "config theme");
        check(!loaded.minimapEnabled, "config minimap flag");
        check(loaded.minimapSizeIndex >= 0 && loaded.minimapSizeIndex < ModConfig.MINIMAP_SIZES.length, "config size clamped");
        check(loaded.minimapZoomIndex == 0, "config zoom clamped");
        check(loaded.minimapCorner == 1, "config corner clamped");
        check(loaded.teleport, "config teleport");
        check(loaded.markerSort == 2, "config sort");

        cfg.theme = theme;
        cfg.minimapEnabled = minimap;
        cfg.minimapSizeIndex = size;
        cfg.minimapZoomIndex = zoom;
        cfg.minimapCorner = corner;
        cfg.teleport = teleport;
        cfg.markerSort = sort;
        cfg.save();
    }

    private void liveMap() {
        MapSession s = MapManager.live();
        check(s != null, "live session");
        String dim = MapManager.liveDim();
        check(dim != null, "live dimension");
        check(s.meta.id != null && !s.meta.id.isEmpty(), "world meta id");
        MapLayer layer = s.layer(dim);
        check(layer != null, "map layer");
        check(!layer.isEmpty(), "map tiles were scanned");

        MapTile tile = layer.getOrCreate(1000, 1000);
        tile.setPixel(0, 0, 0xFF112233);
        check(tile.getPixel(0, 0) == 0xFF112233, "tile pixel roundtrip");
        check(layer.hasData(256000, 256000), "hasData sees a scanned pixel");
        check(!layer.hasData(256001, 256000), "hasData ignores empty pixels");
        check(!layer.hasData(30_000_000, 30_000_000), "hasData false without a tile");

        long key = MapLayer.pack(-5, 7);
        check((int) (key >> 32) == -5, "pack x");
        check((int) key == 7, "pack z");
    }

    private void regions() {
        Region r = new Region();
        r.name = "Area";
        r.dim = "minecraft:overworld";
        r.pts = new double[]{0, 0, 20, 0, 20, 20, 0, 20};
        check(r.pointCount() == 4, "region point count");
        check(r.contains(10, 10), "region contains centre");
        check(!r.contains(-1, 10), "region outside left");
        check(!r.contains(10, -1), "region outside top");
        Region copy = r.copy();
        check(copy.id.equals(r.id) && copy.contains(5, 5), "region copy");
        r.pts = new double[]{0, 0, 20, 0, 10, 20};
        check(r.contains(10, 10), "triangle contains");
        check(!r.contains(1, 18), "triangle outside");

        Region big = new Region();
        big.name = "Big";
        big.dim = "minecraft:overworld";
        big.pts = new double[]{-100, -100, 100, -100, 100, 100, -100, 100};
        Region small = new Region();
        small.name = "Small";
        small.dim = "minecraft:overworld";
        small.pts = new double[]{-10, -10, 10, -10, 10, 10, -10, 10};
        check(Math.abs(big.area() - 40_000) < 0.001, "region area big");
        check(Math.abs(small.area() - 400) < 0.001, "region area small");
        List<Region> outerFirst = List.of(big, small);
        List<Region> innerFirst = List.of(small, big);
        check(Region.innermostAt(outerFirst, "minecraft:overworld", 0, 0) == small, "innermost: outer created first");
        check(Region.innermostAt(innerFirst, "minecraft:overworld", 0, 0) == small, "innermost: inner created first");
        check(Region.innermostAt(outerFirst, "minecraft:overworld", 90, 90) == big, "innermost: only the big one");
        check(Region.innermostAt(outerFirst, "minecraft:overworld", 500, 500) == null, "innermost: outside");
        check(Region.innermostAt(outerFirst, "minecraft:the_nether", 0, 0) == null, "innermost: other dimension");
        small.hidden = true;
        check(Region.innermostAt(outerFirst, "minecraft:overworld", 0, 0) == big, "innermost: hidden is skipped");

        // the same rule must apply to map clicks: a click inside the nested region picks it
        small.hidden = false;
        MapView view = new MapView();
        view.setRect(0, 0, 100, 100);
        view.cx = 0;
        view.cz = 0;
        view.zoom = 1;
        check(view.regionAt(outerFirst, "minecraft:overworld", 50, 50) == small, "regionAt: nested wins");
        check(view.regionAt(outerFirst, "minecraft:overworld", 90, 50) == big, "regionAt: outer area");
        check(view.regionAt(innerFirst, "minecraft:overworld", 50, 50) == small, "regionAt: nested wins (other order)");

        // a click on a name must select that region even when the point lies inside a smaller one
        Region offset = new Region();
        offset.name = "Offset";
        offset.dim = "minecraft:overworld";
        offset.pts = new double[]{-20, -20, 80, -20, 80, 80, -20, 80};
        MapView labels = new MapView();
        labels.setRect(0, 0, 200, 200);
        labels.cx = 0;
        labels.cz = 0;
        labels.zoom = 1;
        Font font = Minecraft.getInstance().font;
        List<Region> both = List.of(big, offset);
        // world (0, 0) is the centre of the big region and inside the offset one
        check(labels.regionAt(both, "minecraft:overworld", 100, 100) == offset, "label test: area picks the smaller");
        check(labels.regionLabelAt(font, both, "minecraft:overworld", null, 100, 100) == big,
                "label test: the name wins over a nested area");
        check(labels.regionLabelAt(font, both, "minecraft:overworld", null, 130, 130) == offset,
                "label test: the offset name is clickable");
        // zoomed out only the selected region keeps its label, so only that one is clickable
        labels.zoom = 0.25f;
        check(labels.regionLabelAt(font, both, "minecraft:overworld", null, 100, 100) == null,
                "label test: hidden names are not clickable");
        check(labels.regionLabelAt(font, both, "minecraft:overworld", big.id, 100, 100) == big,
                "label test: selected name stays clickable");
    }

    private void persistence() {
        MapSession s = MapManager.live();
        String dim = MapManager.liveDim();

        Marker m = new Marker();
        m.name = "Mechanics";
        m.description = "persist";
        m.icon = "house";
        m.dim = dim;
        m.x = 10;
        m.y = 70;
        m.z = -20;
        s.markers.add(m);
        s.saveMarkers();

        Stroke stroke = new Stroke(Stroke.RECT, 0xFF445566, 3, new double[]{0, 0, 8, 8});
        int strokesBefore = s.strokes(dim).size();
        s.strokes(dim).add(stroke);
        s.saveStrokes();

        Region region = new Region();
        region.name = "Mechanics area";
        region.dim = dim;
        region.color = 0xFF336699;
        region.pts = new double[]{0, 0, 8, 0, 8, 8, 0, 8};
        int regionsBefore = s.regions(dim).size();
        s.regions(dim).add(region);
        s.saveRegions();
        flushIo();

        MapSession reloaded = MapSession.open(s.meta);
        Marker loaded = reloaded.marker(m.id);
        check(loaded != null, "marker reloaded");
        check("Mechanics".equals(loaded.name), "marker name reloaded");
        check(loaded.x == 10 && loaded.y == 70 && loaded.z == -20, "marker coordinates reloaded");
        check("persist".equals(loaded.description), "marker description reloaded");
        check(reloaded.strokes(dim).size() == strokesBefore + 1, "drawing reloaded");
        check(reloaded.regions(dim).size() == regionsBefore + 1, "region reloaded");
        Region loadedRegion = reloaded.regions(dim).stream()
                .filter(x -> x.id.equals(region.id)).findFirst().orElse(null);
        check(loadedRegion != null && "Mechanics area".equals(loadedRegion.name), "region name reloaded");
        check(loadedRegion != null && loadedRegion.contains(4, 4), "region shape reloaded");
        check(reloaded.knownDims().contains(dim), "known dimensions");

        s.markers.removeIf(x -> x.id.equals(m.id));
        s.strokes(dim).removeIf(x -> x == stroke);
        s.regions(dim).removeIf(x -> x.id.equals(region.id));
        s.saveMarkers();
        s.saveStrokes();
        s.saveRegions();
        flushIo();
    }

    private void screenshots() {
        MapSession s = MapManager.live();
        Marker m = new Marker();
        m.name = "Shot";
        m.dim = MapManager.liveDim();
        s.markers.add(m);
        s.saveMarkers();

        Path src = Storage.root().resolve("mechanics_src.png");
        try {
            Files.createDirectories(src.getParent());
            NativeImage img = new NativeImage(2, 2, false);
            img.setPixel(0, 0, 0xFFFF0000);
            img.writeToFile(src);
            img.close();

            String name = ImageCache.importImage(src, s.screenshotsDir()).get(15, TimeUnit.SECONDS);
            check(name != null, "image imported");
            check(Files.exists(s.screenshot(name)), "image file exists");
            m.screenshots.add(name);
            s.saveMarkers();
            flushIo();

            MapSession reloaded = MapSession.open(s.meta);
            Marker loaded = reloaded.marker(m.id);
            check(loaded != null && loaded.screenshots.contains(name), "screenshot persisted");

            m.screenshots.remove(name);
            s.saveMarkers();
            Files.deleteIfExists(s.screenshot(name));
            Files.deleteIfExists(src);
        } catch (Exception e) {
            throw new AssertionError("[AtlasMapExtended mechanics] screenshot pipeline", e);
        } finally {
            s.markers.removeIf(x -> x.id.equals(m.id));
            s.saveMarkers();
            ImageCache.clear();
        }
    }

    private void waypointShare() {
        Marker m = new Marker();
        m.name = "Base Camp";
        m.x = 120;
        m.y = 65;
        m.z = -300;
        m.dim = "minecraft:overworld";
        m.color = 0xFF5500;
        m.icon = "pin";

        String shareStr = WaypointShare.toShareString(m, "Player1", "*");
        check(shareStr.startsWith("[name:Base Camp, x:120, y:65, z:-300"), "waypoint serialize base");
        check(shareStr.contains("sharedBy:Player1"), "waypoint serialize sender");

        WaypointShare.ParsedWaypoint wp = WaypointShare.parse(shareStr);
        check(wp != null, "waypoint parse non-null");
        check(Paper.marker("arrow").getPath().endsWith("arrow_n.png"), "arrow marker alias resolves to arrow_n");
        check(Paper.marker("arrow_n_blue").getPath().endsWith("arrow_n.png"), "arrow_n_blue marker alias resolves to arrow_n");
        check("Base Camp".equals(wp.name), "waypoint parse name");
        check(wp.x == 120 && wp.y == 65 && wp.z == -300, "waypoint parse coords");
        check("minecraft:overworld".equals(wp.dim), "waypoint parse dim");
        check(wp.color == 0xFFFF5500, "waypoint parse color");
        check("Player1".equals(wp.sharedBy), "waypoint parse sender");

        String xaeroStr = "xaero-waypoint:Outpost:O:-45:70:890:3:false:0:Internal-overworld-waypoints";
        WaypointShare.ParsedWaypoint xaeroWp = WaypointShare.parse(xaeroStr);
        check(xaeroWp != null, "xaero waypoint parse non-null");
        check("Outpost".equals(xaeroWp.name), "xaero waypoint name");
        check(xaeroWp.x == -45 && xaeroWp.y == 70 && xaeroWp.z == 890, "xaero waypoint coords");

        net.minecraft.network.chat.Component original = net.minecraft.network.chat.Component.literal("Found this: " + shareStr + " see you there!");
        net.minecraft.network.chat.Component transformed = WaypointShare.modifyChatMessage(original);
        check(transformed != null, "chat message transformed");
        check(!transformed.equals(original), "chat message modified");

        Region r = new Region();
        r.name = "Northern Outpost";
        r.dim = "minecraft:overworld";
        r.color = 0x00FF88;
        r.description = "Main fortress";
        r.filled = true;
        r.pts = new double[]{100, 100, 200, 100, 200, 200, 100, 200};

        String regionShare = WaypointShare.toRegionShareString(r, "Player1", "*");
        check(regionShare.contains("name:Northern Outpost") && regionShare.contains("type:region"), "region serialize type");
        check(regionShare.contains("pts:100_100;200_100;200_200;100_200"), "region serialize points");

        WaypointShare.ParsedWaypoint rWp = WaypointShare.parse(regionShare);
        check(rWp != null && rWp.isRegion, "region parsed as region");
        check("Northern Outpost".equals(rWp.name), "region parse name");
        check(rWp.pts != null && rWp.pts.length == 8, "region parse points length");
        check(rWp.pts[0] == 100 && rWp.pts[1] == 100, "region parse first point");
        check(rWp.color == 0xFF00FF88, "region parse color");
        check("Main fortress".equals(rWp.description), "region parse description");

        net.minecraft.network.chat.Component regChat = WaypointShare.modifyChatMessage(net.minecraft.network.chat.Component.literal("Check " + regionShare));
        check(regChat != null && regChat.getString().contains("⬡ Northern Outpost"), "region chat component format");
    }

    private void mapArtDetection() {
        ModConfig cfg = ModConfig.get();
        boolean origCustomStyle = cfg.customMapStyle;
        boolean origFramed3D = cfg.framedMaps3D;

        try {
            HeldMapTextures.clear();
            MapId mapId = new MapId(999);

            // 1. Config disabled -> always false, no scanning overhead
            cfg.customMapStyle = false;
            cfg.framedMaps3D = false;
            MapItemSavedData lockedArt = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD).locked();
            lockedArt.colors = new byte[16384];
            Arrays.fill(lockedArt.colors, (byte) (29 << 2)); // All black sky
            check(!HeldMapTextures.isMapArt(mapId, lockedArt), "isMapArt false when both customMapStyle and framedMaps3D disabled");

            // 2. Enabled customMapStyle
            cfg.customMapStyle = true;

            // Null checks
            check(!HeldMapTextures.isMapArt(null, null), "isMapArt false for null data");
            check(!HeldMapTextures.isMapArt(mapId, null), "isMapArt false for null data with id");

            MapItemSavedData emptyColors = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD).locked();
            emptyColors.colors = null;
            check(!HeldMapTextures.isMapArt(mapId, emptyColors), "isMapArt false for null colors");

            // 3. Unlocked map with art colors -> must NOT be treated as art (prevents false positives during exploration)
            MapItemSavedData unlockedMap = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD);
            unlockedMap.colors = new byte[16384];
            Arrays.fill(unlockedMap.colors, (byte) (29 << 2)); // Black
            check(!HeldMapTextures.isMapArt(new MapId(1001), unlockedMap), "unlocked map is never detected as art");

            // 4. Locked ordinary landscape map (grass, water, dirt, stone) -> must NOT be treated as art
            HeldMapTextures.clear();
            MapId normalId = new MapId(1002);
            MapItemSavedData normalLandscape = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD).locked();
            normalLandscape.colors = new byte[16384];
            for (int i = 0; i < normalLandscape.colors.length; i++) {
                // Biome palette: 1=GRASS, 10=DIRT, 11=STONE, 12=WATER
                int colorId = (i % 4 == 0) ? 1 : (i % 4 == 1) ? 10 : (i % 4 == 2) ? 11 : 12;
                normalLandscape.colors[i] = (byte) (colorId << 2);
            }
            check(!HeldMapTextures.isMapArt(normalId, normalLandscape), "locked normal landscape is not art");

            // 5. Locked map with black background (MapColor.COLOR_BLACK = 29, 100+ pixels, like Photo 2 mob farm)
            HeldMapTextures.clear();
            MapId artId = new MapId(1003);
            MapItemSavedData mobFarmArt = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD).locked();
            mobFarmArt.colors = new byte[16384];
            for (int i = 0; i < 200; i++) {
                mobFarmArt.colors[i] = (byte) (29 << 2);
            }
            for (int i = 200; i < mobFarmArt.colors.length; i++) {
                mobFarmArt.colors[i] = (byte) (11 << 2); // stone
            }
            check(HeldMapTextures.isMapArt(artId, mobFarmArt), "locked map with black sky detected as art");

            // Verify cache hit
            check(HeldMapTextures.isMapArt(artId, mobFarmArt), "cached isMapArt returns true");

            // Verify render texture bypass when art is detected
            check(HeldMapTextures.get(artId, mobFarmArt) == null, "HeldMapTextures.get returns null for art");
            check(HeldMapTextures.getFramed(artId, mobFarmArt) == null, "HeldMapTextures.getFramed returns null for art");

            // 6. Locked map with unnatural dyed palette (cyan = 23, magenta = 16, purple = 24)
            HeldMapTextures.clear();
            MapId dyedId = new MapId(1004);
            MapItemSavedData dyedArt = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD).locked();
            dyedArt.colors = new byte[16384];
            for (int i = 0; i < 150; i++) {
                dyedArt.colors[i] = (byte) (23 << 2); // COLOR_CYAN
            }
            check(HeldMapTextures.isMapArt(dyedId, dyedArt), "locked map with cyan pixels detected as art");

            // 7. Locked map with high color diversity organised in flat blocks
            HeldMapTextures.clear();
            MapId diverseId = new MapId(1005);
            MapItemSavedData diverseArt = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD).locked();
            diverseArt.colors = new byte[16384];
            for (int i = 0; i < diverseArt.colors.length; i++) {
                int x = i % 128;
                int y = i / 128;
                // 15 distinct colors in 8x8 blocks -> large flat areas
                int colorId = ((x / 8) + (y / 8) * 16) % 15 + 1;
                diverseArt.colors[i] = (byte) (colorId << 2);
            }
            check(HeldMapTextures.isMapArt(diverseId, diverseArt), "locked map with 15 blocky colors detected as art");

            // 7b. Same number of colors, but noisy per-pixel -> terrain, not art
            HeldMapTextures.clear();
            MapId noisyId = new MapId(1007);
            MapItemSavedData noisyTerrain = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD).locked();
            noisyTerrain.colors = new byte[16384];
            for (int i = 0; i < noisyTerrain.colors.length; i++) {
                noisyTerrain.colors[i] = (byte) (((i % 15) + 1) << 2);
            }
            check(!HeldMapTextures.isMapArt(noisyId, noisyTerrain), "noisy 15-color terrain is not art");

            // 7c. A simple flat tile of a larger artwork: only 6 natural colors
            HeldMapTextures.clear();
            MapId flatId = new MapId(1008);
            MapItemSavedData flatArt = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD).locked();
            flatArt.colors = new byte[16384];
            for (int i = 0; i < flatArt.colors.length; i++) {
                flatArt.colors[i] = (byte) (((i / 2048) % 6 + 1) << 2);
            }
            check(HeldMapTextures.isMapArt(flatId, flatArt), "flat 6-color tile detected as art");

            // 8. Normal terrain with small artificial element (< 100 pixels, e.g. 30 black pixels)
            HeldMapTextures.clear();
            MapId houseId = new MapId(1006);
            MapItemSavedData terrainWithSmallHut = MapItemSavedData.createFresh(0, 0, (byte) 0, false, false, Level.OVERWORLD).locked();
            terrainWithSmallHut.colors = new byte[16384];
            for (int i = 0; i < 30; i++) {
                terrainWithSmallHut.colors[i] = (byte) (29 << 2); // 30 black pixels
            }
            for (int i = 30; i < terrainWithSmallHut.colors.length; i++) {
                terrainWithSmallHut.colors[i] = (byte) (1 << 2); // grass
            }
            check(!HeldMapTextures.isMapArt(houseId, terrainWithSmallHut), "terrain with small black feature (<100 px) is not art");

            // 9. Cache clearing
            HeldMapTextures.clear();
            check(HeldMapTextures.isMapArt(artId, mobFarmArt), "recomputed after cache clear");

        } finally {
            cfg.customMapStyle = origCustomStyle;
            cfg.framedMaps3D = origFramed3D;
            HeldMapTextures.clear();
        }
    }
}
