package dev.chunkobservatory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import com.mojang.brigadier.CommandDispatcher;
import dev.chunkobservatory.RegionStore.Chunk;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

public final class TrackerTest {
    private static final UUID ALEX = new UUID(0, 1);
    private static final UUID STEVE = new UUID(0, 2);
    private static final Chunk BORDER = chunk("minecraft:overworld", -1, -32);
    private static final Chunk NEIGHBOR = chunk("minecraft:overworld", 0, -32);
    private static final Chunk CUSTOM = chunk("custom:overworld", -1, -32);

    public static void main(String[] args) throws IOException {
        Path directory = Files.createTempDirectory("chunk-observatory-test");
        try {
            var store = new RegionStore(directory);
            trackingAndRestart(store);
            failedRegionAndRetry(store);
            saturatedTracker(directory);
            commandRegistration();
            FrameworkTest.run();
            dev.chunkobservatory.api.WorldRouteTest.run();
            dev.chunkobservatory.api.RouteEquivalenceTest.run();
            ResidenceTest.run();
            System.out.println("OK: visitas, contadores, dimensoes, regioes, reinicio, recuperacao e comandos.");
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void saturatedTracker(Path directory) throws IOException {
        var store = new RegionStore(directory.resolve("capacity"));
        Path file = store.path(BORDER.region());
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[]{0});
        var errors = new ArrayList<String>();
        var unit = new Activity(1, 0, 0);
        try (var tracker = new ActivityTracker(store, (message, failure) -> errors.add(message), 1)) {
            tracker.add(ALEX, BORDER, unit);
            tracker.add(STEVE, BORDER, unit);
            tracker.flush();
            tracker.query(NEIGHBOR, null).join();
            tracker.add(ALEX, BORDER, unit);
            tracker.flush();
            tracker.query(NEIGHBOR, null).join();
            tracker.add(STEVE, BORDER, unit);
            tracker.flush();
            tracker.query(NEIGHBOR, null).join();
            equal(true, errors.stream().anyMatch(message -> message.contains("Limite de atividade")));
            equal(true, errors.stream().anyMatch(message -> message.contains("Limite de recuperação")));
            // Saturation in one damaged region must not prevent writes to a healthy region.
            Path other = store.path(CUSTOM.region());
            Files.createDirectories(other.getParent());
            Files.write(other, new byte[]{0});
            tracker.add(STEVE, CUSTOM, unit);
            tracker.flush();
            tracker.query(NEIGHBOR, null).join();
            tracker.add(ALEX, NEIGHBOR, unit);
            tracker.flush();
            equal(unit, tracker.query(NEIGHBOR, ALEX).join());
            Files.delete(other);
            equal(Activity.ZERO, tracker.query(CUSTOM, STEVE).join());
            Files.delete(file);
            tracker.flush();
            equal(new Activity(2, 0, 0), tracker.query(BORDER, ALEX).join());
            equal(Activity.ZERO, tracker.query(BORDER, STEVE).join());
            tracker.add(STEVE, BORDER, unit);
        }
        try (var tracker = new ActivityTracker(store, TrackerTest::unexpectedError)) {
            equal(unit, tracker.query(BORDER, STEVE).join());
        }
    }

    private static void commandRegistration() {
        new ChunkObservatory();
        NeoForge.EVENT_BUS.start();
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        NeoForge.EVENT_BUS.post(new RegisterCommandsEvent(dispatcher, Commands.CommandSelection.DEDICATED, null));
        equal(true, dispatcher.findNode(List.of("chunkobservatory", "status")).getCommand() != null);
        equal(true, dispatcher.findNode(List.of("chunkobservatory", "profile", "uuid")).getCommand() != null);
        equal(true, dispatcher.findNode(List.of("chunkobservatory", "budget", "micros", "callbacks")).getCommand() != null);
        equal(true, dispatcher.findNode(List.of("chunkactivity")).getCommand() != null);
        equal(true, dispatcher.findNode(List.of("chunkactivity", "player", "uuid")).getCommand() != null);
        equal(true, dispatcher.findNode(List.of("chunkactivity", "at", "chunkX", "chunkZ")).getCommand() != null);
        equal(true, dispatcher.findNode(List.of("chunkactivity", "at", "chunkX", "chunkZ", "player", "uuid"))
                .getCommand() != null);
    }

    private static void trackingAndRestart(RegionStore store) throws IOException {
        equal(-1, BORDER.region().x());
        equal(-1, BORDER.region().z());
        equal(31, BORDER.slot());
        equal(0, NEIGHBOR.region().x());

        try (var tracker = new ActivityTracker(store, TrackerTest::unexpectedError)) {
            tracker.beginTick();
            observe(tracker, ALEX, BORDER);
            observe(tracker, STEVE, BORDER);
            tracker.add(ALEX, NEIGHBOR, new Activity(0, 2, 0));
            tracker.beginTick();
            observe(tracker, ALEX, BORDER);
            observe(tracker, STEVE, CUSTOM);
            tracker.add(STEVE, CUSTOM, new Activity(0, 0, 1));
            equal(new Activity(3, 0, 0), tracker.query(BORDER, null).join());
            equal(new Activity(2, 0, 0), tracker.query(BORDER, ALEX).join());
            tracker.flush();
            tracker.beginTick();
            observe(tracker, ALEX, NEIGHBOR);
            observe(tracker, STEVE, CUSTOM);
            tracker.leave(STEVE);
            tracker.beginTick();
            observe(tracker, ALEX, NEIGHBOR);
            equal(new Activity(2, 2, 0), tracker.query(NEIGHBOR, ALEX).join());
            equal(new Activity(2, 0, 1), tracker.query(CUSTOM, STEVE).join());
        }

        var path = store.path(CUSTOM.region());
        Files.setLastModifiedTime(path, FileTime.fromMillis(10_000));
        FileTime originalTime = Files.getLastModifiedTime(path);
        try (var tracker = new ActivityTracker(store, TrackerTest::unexpectedError)) {
            equal(new Activity(3, 0, 0), tracker.query(BORDER, null).join());
            equal(new Activity(2, 2, 0), tracker.query(NEIGHBOR, null).join());
            equal(Activity.ZERO, tracker.query(NEIGHBOR, STEVE).join());
            equal(new Activity(2, 0, 1), tracker.query(CUSTOM, null).join());
            tracker.add(ALEX, BORDER, new Activity(0, 1, 0));
        }
        equal(originalTime, Files.getLastModifiedTime(path));
    }

    private static void failedRegionAndRetry(RegionStore store) throws IOException {
        Path damagedPath = store.path(BORDER.region());
        byte[] backup = Files.readAllBytes(damagedPath);
        byte[] damaged = Arrays.copyOf(backup, backup.length - 1);
        Files.write(damagedPath, damaged);

        List<String> errors = new ArrayList<>();
        try (var tracker = new ActivityTracker(store, (message, failure) -> errors.add(message))) {
            tracker.add(ALEX, BORDER, new Activity(0, 1, 0));
            tracker.add(ALEX, NEIGHBOR, new Activity(0, 0, 1));
            tracker.flush();
            equal(new Activity(2, 2, 1), tracker.query(NEIGHBOR, null).join());
            equal(1, errors.size());
            equal(true, Arrays.equals(damaged, Files.readAllBytes(damagedPath)));
            try {
                tracker.query(BORDER, null).join();
                throw new AssertionError("Uma região corrompida não deveria retornar dados.");
            } catch (CompletionException expected) {
                equal(java.io.UncheckedIOException.class, expected.getCause().getClass());
            }
            Files.write(damagedPath, backup);
            equal(new Activity(3, 2, 0), tracker.query(BORDER, null).join());
            tracker.flush();
        }
        try (var tracker = new ActivityTracker(store, TrackerTest::unexpectedError)) {
            equal(new Activity(3, 2, 0), tracker.query(BORDER, null).join());
            equal(new Activity(2, 2, 1), tracker.query(NEIGHBOR, null).join());
        }
    }

    private static void observe(ActivityTracker tracker, UUID player, Chunk chunk) {
        tracker.observe(player, chunk.dimension(), chunk.position());
    }

    private static Chunk chunk(String dimension, int x, int z) {
        return new Chunk(dimension, Integer.toUnsignedLong(x) | ((long) z << 32));
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Esperado " + expected + ", recebido " + actual);
        }
    }

    private static void unexpectedError(String message, Throwable failure) {
        throw new AssertionError(message, failure);
    }
}
