package dev.chunkobservatory;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

final class RegionStore {
    private static final int MAGIC = 0x434F4253;
    private static final int VERSION = 1;
    private static final int PLAYER_BYTES = 5 * Long.BYTES;
    private final Path root;

    record Chunk(String dimension, long position) {
        Region region() {
            return new Region(dimension, x() >> 5, z() >> 5);
        }

        int slot() {
            return (x() & 31) | ((z() & 31) << 5);
        }

        private int x() {
            return (int) position;
        }

        private int z() {
            return (int) (position >>> 32);
        }
    }

    record Region(String dimension, int x, int z) {}

    RegionStore(Path root) {
        this.root = root;
    }

    Path path(Region region) {
        // Hex keeps dimension identifiers distinct on case-insensitive filesystems.
        String dimension = HexFormat.of().formatHex(region.dimension().getBytes(StandardCharsets.UTF_8));
        Path directory = root;
        for (int offset = 0; offset < dimension.length(); offset += 120) {
            directory = directory.resolve(dimension.substring(offset, Math.min(offset + 120, dimension.length())));
        }
        return directory.resolve("r." + region.x() + "." + region.z() + ".bin");
    }

    Map<Integer, Map<UUID, Activity>> read(Region region) throws IOException {
        var chunks = new HashMap<Integer, Map<UUID, Activity>>();
        Path path = path(region);
        long remaining;
        var channel = FileChannel.open(path, StandardOpenOption.READ);
        try (channel; var input = new DataInputStream(new BufferedInputStream(Channels.newInputStream(channel)))) {
            remaining = channel.size() - Integer.BYTES - 1 - Short.BYTES;
            if (input.readInt() != MAGIC || input.readUnsignedByte() != VERSION) {
                throw new IOException("Formato de atividade desconhecido em " + path);
            }

            int count = input.readUnsignedShort();
            if (count > 1024) {
                throw new IOException("Número inválido de chunks em " + path);
            }
            for (int index = 0; index < count; index++) {
                int slot = input.readUnsignedShort();
                int players = input.readInt();
                remaining -= Short.BYTES + Integer.BYTES;
                if (slot >= 1024 || players < 1 || players > remaining / PLAYER_BYTES || chunks.containsKey(slot)) {
                    throw new IOException("Registro de chunk inválido em " + path);
                }
                remaining -= (long) players * PLAYER_BYTES;
                var entries = new HashMap<UUID, Activity>();
                chunks.put(slot, entries);
                for (int player = 0; player < players; player++) {
                    var uuid = new UUID(input.readLong(), input.readLong());
                    var activity = new Activity(input.readLong(), input.readLong(), input.readLong());
                    if (activity.ticks() < 0 || activity.placed() < 0 || activity.broken() < 0
                            || entries.putIfAbsent(uuid, activity) != null) {
                        throw new IOException("Registro de jogador inválido em " + path);
                    }
                }
            }
            if (input.read() != -1) {
                throw new IOException("Dados excedentes em " + path);
            }
        }
        return chunks;
    }

    Map<Integer, Map<UUID, Activity>> readOrEmpty(Region region) throws IOException {
        try {
            return read(region);
        } catch (NoSuchFileException missing) {
            return new HashMap<>();
        }
    }

    void write(Region region, Map<Integer, Map<UUID, Activity>> chunks) throws IOException {
        Path target = path(region);
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), "activity-", ".tmp");
        try {
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE);
                    var output = new DataOutputStream(new BufferedOutputStream(Channels.newOutputStream(channel)))) {
                output.writeInt(MAGIC);
                output.writeByte(VERSION);
                output.writeShort(chunks.size());
                for (var chunk : chunks.entrySet()) {
                    output.writeShort(chunk.getKey());
                    output.writeInt(chunk.getValue().size());
                    for (var player : chunk.getValue().entrySet()) {
                        output.writeLong(player.getKey().getMostSignificantBits());
                        output.writeLong(player.getKey().getLeastSignificantBits());
                        output.writeLong(player.getValue().ticks());
                        output.writeLong(player.getValue().placed());
                        output.writeLong(player.getValue().broken());
                    }
                }
                output.flush();
                channel.force(true);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }
}
