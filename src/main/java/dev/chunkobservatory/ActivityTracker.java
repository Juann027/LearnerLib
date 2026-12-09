package dev.chunkobservatory;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;

import dev.chunkobservatory.RegionStore.Chunk;
import dev.chunkobservatory.RegionStore.Region;

// The server thread owns visits and changes. The worker owns failedWrites and all disk access.
final class ActivityTracker implements AutoCloseable {
    private final RegionStore store;
    private final BiConsumer<String, Throwable> reportError;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> new Thread(task, "chunk-observatory-io"));
    private final Map<UUID, Visit> visits = new HashMap<>();
    private static final int CACHE_REGIONS = 8;
    private static final int CACHE_ENTRIES_PER_REGION = 4096;
    private final Map<Region, Map<Integer, Map<UUID, Activity>>> failedWrites = new HashMap<>();
    private final LinkedHashMap<Region, Map<Integer, Map<UUID, Activity>>> regionCache =
            new LinkedHashMap<>(16, 0.75f, true);
    private Map<Chunk, Map<UUID, Activity>> changes = new HashMap<>();
    private CompletableFuture<Void> saving = CompletableFuture.completedFuture(null);
    private CompletableFuture<Activity> reading = CompletableFuture.completedFuture(Activity.ZERO);
    static final int PENDING_LIMIT = 16384;
    private final int pendingLimit;
    private int changeEntries;
    private int retryEntries;
    private long droppedChanges;
    private long tick;

    private static final class Visit {
        private final Chunk chunk;
        private long accountedThrough;

        private Visit(Chunk chunk, long accountedThrough) {
            this.chunk = chunk;
            this.accountedThrough = accountedThrough;
        }
    }

    ActivityTracker(RegionStore store, BiConsumer<String, Throwable> reportError) {
        this(store, reportError, PENDING_LIMIT);
    }

    ActivityTracker(RegionStore store, BiConsumer<String, Throwable> reportError, int pendingLimit) {
        this.pendingLimit = pendingLimit;
        this.store = store;
        this.reportError = reportError;
    }

    void beginTick() {
        tick++;
    }

    void observe(UUID player, String dimension, long position) {
        Visit visit = visits.get(player);
        if (visit != null && visit.chunk.position() == position && visit.chunk.dimension().equals(dimension)) {
            return;
        }
        if (visit != null) {
            account(player, visit, tick - 1);
        }
        visits.put(player, new Visit(new Chunk(dimension, position), tick - 1));
    }

    void leave(UUID player) {
        Visit visit = visits.remove(player);
        if (visit != null) {
            account(player, visit, tick);
        }
    }

    void add(UUID player, Chunk chunk, Activity activity) {
        var records = changes.get(chunk);
        if (records == null || !records.containsKey(player)) {
            if (changeEntries >= pendingLimit) {
                droppedChanges++;
                return;
            }
            changeEntries++;
        }
        changes.computeIfAbsent(chunk, key -> new HashMap<>()).merge(player, activity, Activity::plus);
    }

    private void account(UUID player, Visit visit, long through) {
        long elapsed = through - visit.accountedThrough;
        if (elapsed > 0) {
            add(player, visit.chunk, new Activity(elapsed, 0, 0));
            visit.accountedThrough = through;
        }
    }

    private Map<Chunk, Map<UUID, Activity>> takeChanges() {
        visits.forEach((player, visit) -> account(player, visit, tick));
        var batch = changes;
        changes = new HashMap<>();
        changeEntries = 0;
        if (droppedChanges > 0) {
            reportError.accept("Limite de atividade atingido. Atualizações descartadas: " + droppedChanges, null);
            droppedChanges = 0;
        }
        return batch;
    }

    void flush() {
        if (saving.isDone()) {
            enqueueFlush();
        }
    }

    private void enqueueFlush() {
        var batch = takeChanges();
        saving = CompletableFuture.runAsync(() -> persist(batch), worker);
    }

    private void persist(Map<Chunk, Map<UUID, Activity>> batch) {
        Map<Region, Map<Integer, Map<UUID, Activity>>> incoming = new HashMap<>();
        batch.forEach((chunk, players) ->
                incoming.computeIfAbsent(chunk.region(), key -> new HashMap<>()).put(chunk.slot(), players));
        var regions = new java.util.HashSet<>(failedWrites.keySet());
        regions.addAll(incoming.keySet());
        long dropped = 0;
        for (var region : regions) {
            var retry = failedWrites.get(region);
            var fresh = incoming.get(region);
            regionCache.remove(region);
            try {
                var stored = store.readOrEmpty(region);
                if (retry != null) {
                    retry.forEach((slot, players) -> mergePlayers(stored, slot, players));
                }
                if (fresh != null) {
                    fresh.forEach((slot, players) -> mergePlayers(stored, slot, players));
                }
                store.write(region, stored);
                if (retry != null) {
                    retry.values().forEach(players -> retryEntries -= players.size());
                    failedWrites.remove(region);
                }
                cache(region, stored);
            } catch (IOException failure) {
                if (fresh != null) {
                    dropped += retainFailed(region, fresh);
                }
                reportError.accept("Falha ao gravar atividade na região " + region, failure);
            }
        }
        if (dropped > 0) {
            reportError.accept("Limite de recuperação atingido. Registros descartados: " + dropped, null);
        }
    }

    private long retainFailed(Region region, Map<Integer, Map<UUID, Activity>> fresh) {
        var chunks = failedWrites.get(region);
        long dropped = 0;
        for (var slot : fresh.entrySet()) {
            var records = chunks == null ? null : chunks.get(slot.getKey());
            for (var entry : slot.getValue().entrySet()) {
                if (records == null || !records.containsKey(entry.getKey())) {
                    if (retryEntries >= pendingLimit) {
                        dropped++;
                        continue;
                    }
                    retryEntries++;
                    if (chunks == null) {
                        chunks = new HashMap<>();
                        failedWrites.put(region, chunks);
                    }
                    if (records == null) {
                        records = new HashMap<>();
                        chunks.put(slot.getKey(), records);
                    }
                }
                records.merge(entry.getKey(), entry.getValue(), Activity::plus);
            }
        }
        return dropped;
    }

    private static void mergePlayers(Map<Integer, Map<UUID, Activity>> chunks, int slot, Map<UUID, Activity> players) {
        var stored = chunks.computeIfAbsent(slot, key -> new HashMap<>());
        players.forEach((player, activity) -> stored.merge(player, activity, Activity::plus));
    }

    CompletableFuture<Activity> query(Chunk chunk, UUID player) {
        if (!reading.isDone()) {
            return null;
        }
        Activity recent = summarize(changes.get(chunk), player);
        if (player == null) {
            for (var visit : visits.values()) {
                recent = includeVisit(recent, chunk, visit);
            }
        } else {
            recent = includeVisit(recent, chunk, visits.get(player));
        }

        Activity snapshot = recent;
        reading = CompletableFuture.supplyAsync(() -> {
            try {
                var region = chunk.region();
                var records = regionCache.get(region);
                if (records == null) {
                    records = store.readOrEmpty(region);
                    cache(region, records);
                }
                Activity stored = summarize(records.get(chunk.slot()), player);
                var failed = failedWrites.get(region);
                return stored.plus(failed == null ? Activity.ZERO : summarize(failed.get(chunk.slot()), player))
                        .plus(snapshot);
            } catch (IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }, worker);
        return reading;
    }

    private Activity includeVisit(Activity recent, Chunk chunk, Visit visit) {
        return visit != null && visit.chunk.equals(chunk)
                ? recent.plus(new Activity(tick - visit.accountedThrough, 0, 0)) : recent;
    }

    private void cache(Region region, Map<Integer, Map<UUID, Activity>> records) {
        int count = 0;
        for (var players : records.values()) {
            if (players.size() > CACHE_ENTRIES_PER_REGION - count) {
                return;
            }
            count += players.size();
        }
        regionCache.put(region, records);
        if (regionCache.size() > CACHE_REGIONS) {
            regionCache.pollFirstEntry();
        }
    }

    private static Activity summarize(Map<UUID, Activity> players, UUID player) {
        if (players == null) {
            return Activity.ZERO;
        }
        if (player != null) {
            return players.getOrDefault(player, Activity.ZERO);
        }
        Activity total = Activity.ZERO;
        for (Activity activity : players.values()) {
            total = total.plus(activity);
        }
        return total;
    }

    @Override
    public void close() {
        enqueueFlush();
        try {
            saving.join();
            if (!failedWrites.isEmpty()) {
                reportError.accept("Atividade pendente em " + failedWrites.size() + " região(ões) no encerramento.", null);
            }
        } finally {
            worker.shutdown();
        }
    }
}
