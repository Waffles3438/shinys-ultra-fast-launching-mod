package com.github.awruff.quickdraw;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.util.log.Log;
import net.fabricmc.loader.impl.util.log.LogCategory;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.zip.CRC32;

final class TransformCache {
    private static final class Entry {
        final long inputCrc;
        final byte[] data;

        Entry(long inputCrc, byte[] data) {
            this.inputCrc = inputCrc;
            this.data = data;
        }
    }

    private final Path file;
    private final byte[] fingerprint;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private volatile boolean dirty;

    private TransformCache(Path file, byte[] fingerprint) {
        this.file = file;
        this.fingerprint = fingerprint;
    }

    static TransformCache open() throws Exception {
        Path file = FabricLoader.getInstance().getGameDir().resolve(".fabric").resolve("ultrafastlaunch").resolve("transform-cache.bin");
        TransformCache cache = new TransformCache(file, computeFingerprint());
        cache.load();
        Runtime.getRuntime().addShutdownHook(new Thread(cache::save, "UltraFastLaunch cache save"));
        return cache;
    }

    static long crc(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, data.length);
        return crc.getValue();
    }

    byte[] lookup(String name, byte[] input, long inputCrc) {
        Entry entry = entries.get(name);
        if (entry == null || entry.inputCrc != inputCrc) return null;
        return entry.data.length == 0 ? input : entry.data;
    }

    void store(String name, byte[] input, long inputCrc, byte[] output) {
        entries.put(name, new Entry(inputCrc, Arrays.equals(input, output) ? new byte[0] : output));
        dirty = true;
    }

    private void load() {
        if (!Files.isRegularFile(file)) return;
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(Files.readAllBytes(file)));
            byte[] stored = new byte[fingerprint.length];
            if (in.read(stored) != stored.length || !Arrays.equals(stored, fingerprint)) {
                Log.info(LogCategory.MIXIN, "[UltraFastLaunch] Mods or environment changed, rebuilding transform cache");
                return;
            }
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                long inputCrc = in.readLong();
                int length = in.readInt();
                if (length > in.available()) throw new EOFException();
                byte[] data = new byte[length];
                in.readFully(data);
                entries.put(name, new Entry(inputCrc, data));
            }
            Log.info(LogCategory.MIXIN, "[UltraFastLaunch] Loaded %d cached classes", count);
        } catch (IOException | RuntimeException e) {
            entries.clear();
            Log.warn(LogCategory.MIXIN, "[UltraFastLaunch] Transform cache unreadable, rebuilding", e);
        }
    }

    private void save() {
        if (!dirty) return;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            List<Map.Entry<String, Entry>> snapshot = new ArrayList<>(entries.entrySet());
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16))) {
                out.write(fingerprint);
                out.writeInt(snapshot.size());
                for (Map.Entry<String, Entry> e : snapshot) {
                    Entry entry = e.getValue();
                    out.writeUTF(e.getKey());
                    out.writeLong(entry.inputCrc);
                    out.writeInt(entry.data.length);
                    out.write(entry.data);
                }
            }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
            Log.info(LogCategory.MIXIN, "[UltraFastLaunch] Saved %d cached classes", snapshot.size());
        } catch (IOException e) {
            Log.warn(LogCategory.MIXIN, "[UltraFastLaunch] Failed to save transform cache", e);
        }
    }

    private static byte[] computeFingerprint() throws Exception {
        FabricLoader loader = FabricLoader.getInstance();
        List<String> lines = new ArrayList<>();

        lines.add("format=4");
        lines.add("java=" + System.getProperty("java.version") + "|" + System.getProperty("java.vendor"));

        for (String key : System.getProperties().stringPropertyNames()) {
            if (key.startsWith("mixin.") || key.startsWith("fabric.")) lines.add("prop:" + key + "=" + System.getProperty(key));
        }

        for (ModContainer mod : loader.getAllMods()) {
            if (mod.getOrigin().getKind() != ModOrigin.Kind.PATH) continue;
            for (Path p : mod.getOrigin().getPaths()) lines.add(describe(p.toAbsolutePath().normalize()));
        }
        for (Path p : FabricLauncherBase.getLauncher().getClassPath()) lines.add(describe(p.toAbsolutePath().normalize()));

        Path configDir = loader.getConfigDir();
        if (Files.isDirectory(configDir)) {
            try (Stream<Path> walk = Files.walk(configDir, 2)) {
                walk.filter(TransformCache::isMixinConfig).forEach(p -> lines.add(describeConfig(p)));
            }
        }
        Collections.sort(lines);

        return MessageDigest.getInstance("SHA-256").digest(String.join("\0", lines).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isMixinConfig(Path p) {
        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return (name.contains("mixin") || name.endsWith(".properties")) && Files.isRegularFile(p);
    }

    private static String describe(Path abs) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(abs, BasicFileAttributes.class);
            return abs + "|" + attrs.size() + "|" + attrs.lastModifiedTime().toMillis();
        } catch (IOException e) {
            return abs + "|missing";
        }
    }

    // Mods like Sodium, Lithium, some others toggle mixins from a config file.
    // This attempts to keep the cache valid even in those cases.
    private static String describeConfig(Path p) {
        Path abs = p.toAbsolutePath().normalize();
        try {
            List<String> lines = new ArrayList<>();
            for (String line : Files.readAllLines(abs, StandardCharsets.ISO_8859_1)) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#") && !trimmed.startsWith("!")) lines.add(trimmed);
            }
            if (abs.getFileName().toString().endsWith(".properties")) Collections.sort(lines);
            return "config:" + abs + "|" + String.join("\n", lines);
        } catch (IOException e) {
            return "config:" + abs + "|unreadable";
        }
    }
}
