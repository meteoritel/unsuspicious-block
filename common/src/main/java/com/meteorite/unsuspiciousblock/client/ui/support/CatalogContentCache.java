package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogIdentity;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogReadSnapshot;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.TableDetailData;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncTableDetailPayload;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.regex.Pattern;

/** 以规范内容摘要跨连接复用静态目录，磁盘操作与解码统一交给单个后台线程。 */
public final class CatalogContentCache {
    private static final String CLIENT_DATA_DIR = "usb_client_data";
    private static final String CACHE_DIR = "usb_cache";
    private static final String CATALOG_DIR = "catalog";
    private static final int FORMAT_VERSION = 3;
    private static final int MAGIC = 0x55424343; // UBCC
    private static final int HEADER_BYTES = 3 * Integer.BYTES + Byte.BYTES;
    private static final int CAPACITY = 64 * 1024 * 1024;
    private static final Pattern BLOCK_NAME = Pattern.compile("v([0-9]+)-(index|table)-[0-9a-f]{64}\\.bin");
    private static final String VERSION_PREFIX = "v" + FORMAT_VERSION + "-";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "UnsuspiciousBlock catalog cache");
        thread.setDaemon(true);
        return thread;
    });

    private enum Content {
        INDEX("index", Kind.CATALOG),
        TABLE("table", Kind.TABLE_DETAIL);

        private final String name;
        private final int limit;

        Content(String name, Kind kind) {
            this.name = name;
            this.limit = kind.maxBytes();
        }

        private String fileName(String hash) {
            return VERSION_PREFIX + name + "-" + hash + ".bin";
        }
    }

    private final Path directory;
    private final Path manifest;
    private final LinkedHashMap<String, Long> entries = new LinkedHashMap<>(16, 0.75F, true);
    private long occupied;
    private boolean initialized;

    CatalogContentCache(Path gameDirectory) {
        directory = gameDirectory.resolve(CLIENT_DATA_DIR).resolve(CACHE_DIR).resolve(CATALOG_DIR);
        manifest = directory.resolve("lru.txt");
    }

    /** 以公告摘要读取索引，解码仍使用当前连接的注册表。 */
    CompletableFuture<@Nullable CatalogIndexData> readIndex(CatalogIdentity identity, RegistryAccess registries) {
        return read(Content.INDEX, identity.hash(), body ->
                CatalogReadSnapshot.decodeCanonical(body, identity, registries, null));
    }

    /** 通过索引发布的摘要读取详情，同一块可跨目录代次复用。 */
    public CompletableFuture<@Nullable TableDetailData> readDetail(ResourceLocation table, String hash, RegistryAccess registries) {
        return read(Content.TABLE, hash, body -> SyncTableDetailPayload.decodeCanonical(body, table, hash, registries));
    }

    /** 网络索引经连接和摘要校验后即可交给磁盘线程。 */
    void storeIndex(CatalogIdentity identity, byte[] wire) {
        store(Content.INDEX, identity.hash(), wire);
    }

    /** 网络详情经票据和正文校验后才允许写入共享缓存。 */
    public void storeDetail(String hash, byte[] wire) {
        store(Content.TABLE, hash, wire);
    }

    private <T> CompletableFuture<@Nullable T> read(Content content, String hash, Function<byte[], T> decode) {
        String name = content.fileName(hash);
        return CompletableFuture.supplyAsync(() -> {
            try {
                initialize();
                Long size = entries.get(name);
                if (size == null) return null;
                T data;
                try {
                    data = decode.apply(readBody(content, size, directory.resolve(name)));
                } catch (EOFException | NoSuchFileException | RuntimeException corrupt) {
                    Constants.LOG.debug("{}Discarding invalid archaeology catalog cache block {}", Constants.LOG_TAG, name, corrupt);
                    remove(name);
                    persistManifest();
                    return null;
                }
                persistManifest();
                return data;
            } catch (IOException | DirectoryIteratorException exception) {
                Constants.LOG.debug("{}Failed to read archaeology catalog cache block {}", Constants.LOG_TAG, name, exception);
                return null;
            }
        }, IO);
    }

    private byte[] readBody(Content content, long size, Path file) throws IOException {
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)))) {
            if (input.readInt() != MAGIC || input.readInt() != FORMAT_VERSION || input.readUnsignedByte() != content.ordinal()) {
                throw new DecoderException("Invalid catalog cache block header");
            }
            int length = input.readInt();
            if (length <= 0 || length > JournalWireCompression.maxWireBytes(content.limit) || size != HEADER_BYTES + length) {
                throw new DecoderException("Invalid catalog cache block length");
            }
            byte[] wire = new byte[length];
            input.readFully(wire);
            if (input.read() != -1) throw new DecoderException("Unexpected trailing catalog cache bytes");
            return JournalWireCompression.decode(wire, content.limit);
        }
    }

    private void store(Content content, String hash, byte[] wire) {
        String name = content.fileName(hash);
        long size = HEADER_BYTES + wire.length;
        long footprint = footprint(name, size);
        if (footprint > CAPACITY) return;
        IO.execute(() -> {
            try {
                initialize();
                if (entries.get(name) == null) {
                    evictTo(CAPACITY - footprint);
                    replace(directory.resolve(name), output -> {
                        output.writeInt(MAGIC);
                        output.writeInt(FORMAT_VERSION);
                        output.writeByte(content.ordinal());
                        output.writeInt(wire.length);
                        output.write(wire);
                    });
                    entries.put(name, size);
                    occupied += footprint;
                }
                persistManifest();
            } catch (IOException | DirectoryIteratorException exception) {
                Constants.LOG.debug("{}Failed to write archaeology catalog cache block {}", Constants.LOG_TAG, name, exception);
            }
        });
    }

    private void initialize() throws IOException {
        if (initialized) return;
        Files.createDirectories(directory);
        try (var temporaryFiles = Files.newDirectoryStream(directory, "catalog-*.tmp")) {
            for (Path file : temporaryFiles) Files.deleteIfExists(file);
        }
        entries.clear();
        occupied = 0;
        try (var files = Files.newDirectoryStream(directory, "*.bin")) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                var match = BLOCK_NAME.matcher(name);
                if (!match.matches()) continue;
                var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attributes.isDirectory()) continue;
                long size = attributes.size();
                if (!name.startsWith(VERSION_PREFIX) || !attributes.isRegularFile() || size <= HEADER_BYTES || size > CAPACITY) {
                    Files.delete(file);
                    continue;
                }
                entries.put(name, size);
                occupied += footprint(name, size);
            }
        }
        // 清单仅保存访问顺序。块文件为容量和崩溃恢复提供事实来源。
        if (Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) {
            int lineBytes = Content.INDEX.fileName("0".repeat(64)).length() + 1;
            if (Files.size(manifest) <= entries.size() * (long) lineBytes) {
                for (String name : Files.readAllLines(manifest, StandardCharsets.ISO_8859_1)) entries.get(name);
            } else {
                Files.delete(manifest);
            }
        }
        evictTo(CAPACITY);
        initialized = true;
        persistManifest();
    }

    private static long footprint(String name, long size) {
        return size + name.length() + 1; // 清单中的 ASCII 文件名及换行
    }

    private void evictTo(long limit) throws IOException {
        while (occupied > limit) remove(entries.firstEntry().getKey());
    }

    private void remove(String name) throws IOException {
        Files.deleteIfExists(directory.resolve(name));
        occupied -= footprint(name, entries.remove(name));
    }

    private void persistManifest() {
        try {
            replace(manifest, output -> {
                for (String name : entries.keySet()) {
                    output.writeBytes(name);
                    output.writeByte('\n');
                }
            });
        } catch (IOException exception) {
            Constants.LOG.debug("{}Failed to save archaeology catalog cache access order", Constants.LOG_TAG, exception);
        }
    }

    @FunctionalInterface
    private interface Write {
        void write(DataOutputStream output) throws IOException;
    }

    private void replace(Path target, Write write) throws IOException {
        Path temporary = Files.createTempFile(directory, "catalog-", ".tmp");
        try {
            try (var output = new DataOutputStream(new BufferedOutputStream(
                    Files.newOutputStream(temporary, StandardOpenOption.WRITE)))) {
                write.write(output);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
