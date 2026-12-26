package org.webtrade.atlasmapextended.client.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** File layout and JSON helpers. Everything lives in {@code .minecraft/atlasmapextended/}. */
public final class Storage {
    public static final Logger LOG = LoggerFactory.getLogger("AtlasMapExtended");
    public static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Single background thread for disk writes and image decoding, keeps ordering of writes. */
    public static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AtlasMapExtended-IO");
        t.setDaemon(true);
        return t;
    });

    public static void flushIO() {
        try {
            IO.submit(() -> {}).get(3, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }

    private Storage() {
    }

    public static final String DEATH_SCREENSHOTS_FOLDER = "Deaths_Screenshots_For_AtlasMapExtended";

    public static Path root() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("atlasmapextended");
    }

    public static Path deathScreenshotsDir(Path gameDir) {
        return gameDir.resolve("screenshots").resolve(DEATH_SCREENSHOTS_FOLDER);
    }

    public static Path deathScreenshotsDir() {
        return deathScreenshotsDir(Minecraft.getInstance().gameDirectory.toPath());
    }

    public static boolean isDeathScreenshotName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("death_") && lower.endsWith(".png");
    }

    /** Deletes attached screenshot files (world copy + Deaths subfolder copy) for a removed death marker. */
    public static void deleteDeathMarkerScreenshots(Path worldShotsDir, Path deathDir, Marker m) {
        if (m == null || !m.death || m.screenshots == null || m.screenshots.isEmpty()) {
            return;
        }
        List<String> files = new ArrayList<>(m.screenshots);
        IO.execute(() -> deleteDeathFilesNow(worldShotsDir, deathDir, files));
    }

    public static void deleteDeathFilesNow(Path worldShotsDir, Path deathDir, List<String> files) {
        for (String f : files) {
            if (f == null || f.isEmpty()) {
                continue;
            }
            if (worldShotsDir != null) {
                try {
                    Files.deleteIfExists(worldShotsDir.resolve(f));
                } catch (IOException e) {
                    LOG.warn("Failed to delete death marker shot {}", f, e);
                }
            }
            if (deathDir != null) {
                try {
                    Files.deleteIfExists(deathDir.resolve(f));
                    int idx = f.indexOf("death_");
                    if (idx > 0) {
                        Files.deleteIfExists(deathDir.resolve(f.substring(idx)));
                    }
                } catch (IOException e) {
                    LOG.warn("Failed to delete death screenshot {}", f, e);
                }
            }
        }
    }

    /**
     * One-time migration on 1.1.8+: moves referenced death_*.png files from screenshots/
     * into screenshots/Deaths_Screenshots_For_AtlasMapExtended/ and deletes unreferenced ones.
     */
    public static synchronized void migrateDeathScreenshots(Path gameDir, ModConfig cfg, List<Marker> liveMarkers) {
        if (cfg.deathScreenshotsMigrated) {
            return;
        }
        Path shotsDir = gameDir.resolve("screenshots");
        Path deathDir = deathScreenshotsDir(gameDir);
        try {
            List<Path> legacy = new ArrayList<>();
            if (Files.isDirectory(shotsDir)) {
                try (Stream<Path> s = Files.list(shotsDir)) {
                    s.filter(Files::isRegularFile)
                            .filter(p -> isDeathScreenshotName(p.getFileName().toString()))
                            .forEach(legacy::add);
                }
            }
            if (!legacy.isEmpty()) {
                java.util.Set<String> referenced = new java.util.HashSet<>();
                java.util.function.Consumer<List<Marker>> collect = list -> {
                    if (list == null) {
                        return;
                    }
                    for (Marker m : list) {
                        if (m == null || !m.death || m.screenshots == null) {
                            continue;
                        }
                        for (String f : m.screenshots) {
                            if (f == null || f.isEmpty()) {
                                continue;
                            }
                            referenced.add(f.toLowerCase(java.util.Locale.ROOT));
                            int idx = f.indexOf("death_");
                            if (idx >= 0) {
                                referenced.add(f.substring(idx).toLowerCase(java.util.Locale.ROOT));
                            }
                        }
                    }
                };
                collect.accept(liveMarkers);
                Path worldsDir = gameDir.resolve("atlasmapextended").resolve("worlds");
                if (Files.isDirectory(worldsDir)) {
                    Type listType = new TypeToken<List<Marker>>() {}.getType();
                    try (Stream<Path> ws = Files.list(worldsDir)) {
                        ws.filter(Files::isDirectory).forEach(wd -> {
                            Path mf = wd.resolve("markers.json");
                            if (Files.isRegularFile(mf)) {
                                List<Marker> loaded = readJson(mf, listType, List.of());
                                collect.accept(loaded);
                            }
                        });
                    }
                }
                for (Path p : legacy) {
                    String name = p.getFileName().toString();
                    if (referenced.contains(name.toLowerCase(java.util.Locale.ROOT))) {
                        Files.createDirectories(deathDir);
                        Files.move(p, deathDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                        LOG.info("Migrated death screenshot {} to {}", name, deathDir);
                    } else {
                        Files.deleteIfExists(p);
                        LOG.info("Deleted orphaned death screenshot {}", name);
                    }
                }
            }
        } catch (Exception e) {
            LOG.warn("Death screenshots migration failed", e);
        } finally {
            cfg.deathScreenshotsMigrated = true;
            cfg.save();
        }
    }

    private static volatile boolean migrated = false;

    public static synchronized void migrateLegacyIfPresent() {
        if (migrated) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.gameDirectory == null) {
                return;
            }
            migrated = true;
            Path gameDir = mc.gameDirectory.toPath();
            Path legacyRoot = gameDir.resolve("atlasmap");
            if (!Files.isDirectory(legacyRoot)) {
                return;
            }
            Path newRoot = root();
            Files.createDirectories(newRoot);

            Path legacyConfig = legacyRoot.resolve("config.json");
            Path newConfig = newRoot.resolve("config.json");
            if (Files.isRegularFile(legacyConfig) && !Files.exists(newConfig)) {
                try {
                    Files.copy(legacyConfig, newConfig);
                    LOG.info("Migrated legacy config from {} to {}", legacyConfig, newConfig);
                } catch (Exception e) {
                    LOG.warn("Failed to migrate config", e);
                }
            }

            Path legacyWorlds = legacyRoot.resolve("worlds");
            Path newWorlds = newRoot.resolve("worlds");
            if (Files.isDirectory(legacyWorlds)) {
                Files.createDirectories(newWorlds);
                try (Stream<Path> s = Files.list(legacyWorlds)) {
                    s.filter(Files::isDirectory).forEach(oldWorldDir -> {
                        Path target = newWorlds.resolve(oldWorldDir.getFileName());
                        if (!Files.exists(target)) {
                            try {
                                copyRecursive(oldWorldDir, target);
                                LOG.info("Migrated legacy world from {} to {}", oldWorldDir, target);
                            } catch (Exception e) {
                                LOG.warn("Failed to migrate legacy world {}", oldWorldDir, e);
                            }
                        }
                    });
                }
            }
        } catch (Exception e) {
            LOG.warn("Legacy migration failed", e);
        }
    }

    public static void copyRecursive(Path src, Path dst) throws IOException {
        if (!Files.exists(src)) return;
        try (Stream<Path> stream = Files.walk(src)) {
            for (Path path : (Iterable<Path>) stream::iterator) {
                Path rel = src.relativize(path);
                Path destPath = dst.resolve(rel);
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destPath);
                } else {
                    Files.createDirectories(destPath.getParent());
                    Files.copy(path, destPath, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    public static Path worldsDir() {
        migrateLegacyIfPresent();
        return root().resolve("worlds");
    }

    public static Path worldDir(String id) {
        migrateLegacyIfPresent();
        Path root = worldsDir().toAbsolutePath().normalize();
        if (id == null || id.isEmpty()) {
            return root.resolve(sanitize(""));
        }
        try {
            Path dir = root.resolve(id).toAbsolutePath().normalize();
            if (!dir.startsWith(root) || dir.equals(root)) {
                return root.resolve(sanitize(id));
            }
            return dir;
        } catch (java.nio.file.InvalidPathException e) {
            return root.resolve(sanitize(id));
        }
    }

    /** Makes a file name out of any string; non-latin letters are kept, a hash avoids collisions. */
    public static String sanitize(String s) {
        if (s == null) {
            s = "";
        }
        StringBuilder b = new StringBuilder();
        boolean changed = false;
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toLowerCase(s.charAt(i));
            if (Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-') {
                b.append(c);
            } else {
                b.append('_');
                changed = changed || c != ' ';
            }
        }
        String r = b.toString();
        if (changed || r.isEmpty() || ".".equals(r) || "..".equals(r) || r.chars().allMatch(ch -> ch == '_')) {
            r += "_" + Integer.toHexString(s.hashCode());
        }
        return r;
    }

    /** Lower-case ascii only, safe for resource identifiers. */
    public static String asciiId(String s) {
        String r = s.toLowerCase().replaceAll("[^a-z0-9._-]", "_");
        return r + "_" + Integer.toHexString(s.hashCode());
    }

    public static String dimFolder(String dim) {
        return sanitize(dim.replace(':', '_'));
    }

    public static void safeMove(Path src, Path dst) throws IOException {
        try {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return;
        } catch (IOException e) {
            // Atomic move may fail on Windows (sharing violation or unsupported with replace).
        }
        for (int i = 0; i < 5; i++) {
            try {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (IOException e) {
                if (i == 4) {
                    throw e;
                }
                try {
                    Thread.sleep(25);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    public static <T> T readJson(Path file, Type type, T fallback) {
        if (!Files.isRegularFile(file)) {
            return fallback;
        }
        for (int i = 0; i < 3; i++) {
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                T v = GSON.fromJson(r, type);
                return v == null ? fallback : v;
            } catch (Exception e) {
                if (i == 2) {
                    LOG.warn("Failed to read {}", file, e);
                    return fallback;
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    return fallback;
                }
            }
        }
        return fallback;
    }

    public static void writeJson(Path file, Object value) {
        Path tmp = null;
        try {
            Files.createDirectories(file.getParent());
            tmp = file.resolveSibling(file.getFileName() + "." + System.nanoTime() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(value, w);
            }
            safeMove(tmp, file);
        } catch (IOException e) {
            LOG.warn("Failed to write {}", file, e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Serializes now (on the calling thread) and writes the file on the IO thread. */
    public static void writeJsonAsync(Path file, Object value) {
        String json = GSON.toJson(value);
        IO.execute(() -> {
            Path tmp = null;
            try {
                Files.createDirectories(file.getParent());
                tmp = file.resolveSibling(file.getFileName() + "." + System.nanoTime() + ".tmp");
                Files.writeString(tmp, json, StandardCharsets.UTF_8);
                safeMove(tmp, file);
            } catch (IOException e) {
                LOG.warn("Failed to write {}", file, e);
            } finally {
                if (tmp != null) {
                    try {
                        Files.deleteIfExists(tmp);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    public static final Type MARKER_LIST = new TypeToken<List<Marker>>() {
    }.getType();
    public static final Type STROKE_MAP = new TypeToken<java.util.Map<String, List<Stroke>>>() {
    }.getType();
    public static final Type REGION_MAP = new TypeToken<java.util.Map<String, List<Region>>>() {
    }.getType();
    public static final Type RULER_MAP = new TypeToken<java.util.Map<String, List<SavedRuler>>>() {
    }.getType();

    /** Lists all stored worlds, most recently played first. */
    public static List<WorldMeta> listWorlds() {
        migrateLegacyIfPresent();
        List<WorldMeta> out = new ArrayList<>();
        Path dir = worldsDir();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(Files::isDirectory).forEach(p -> {
                WorldMeta m = readJson(p.resolve("meta.json"), WorldMeta.class, null);
                if (m != null) {
                    m.id = p.getFileName().toString();
                    out.add(m);
                }
            });
        } catch (IOException e) {
            LOG.warn("Failed to list worlds", e);
        }
        out.sort(Comparator.comparingLong((WorldMeta m) -> m.lastPlayed).reversed());
        return out;
    }

    public static int countMarkers(String worldId) {
        List<Marker> l = readJson(worldDir(worldId).resolve("markers.json"), MARKER_LIST, List.of());
        return l.size();
    }

    public static void deleteRecursive(Path p) {
        if (!Files.exists(p)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(p)) {
            walk.sorted(Comparator.reverseOrder()).forEach(f -> {
                try {
                    Files.deleteIfExists(f);
                } catch (IOException e) {
                    LOG.warn("Failed to delete {}", f, e);
                }
            });
        } catch (IOException e) {
            LOG.warn("Failed to delete {}", p, e);
        }
    }
}
