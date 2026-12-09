package dev.chunkobservatory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import dev.chunkobservatory.api.SpatialProfile;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.util.INBTSerializable;

final class RecentActivity {
    private static final int MAX_CELLS = 96;
    private static final int MAX_ROUTE = 48;
    private static final long WINDOW = 72_000;
    private static final long MIN_STAY = 200;
    private static final long RETURN_GAP = 1_200;
    private final Map<UUID, Profile> players = new HashMap<>();

    private record Key(ResourceKey<Level> dimension, long chunk) {}

    private static final class Cell {
        long ticks;
        int arrivals;
        long placed;
        long broken;
        long seen;
        int longVisits;
        long lastLongVisit = -1;
        long lastSleep = -1;

        double confidence(long tick) {
            double freshness = 1 - (tick - seen) / (double) WINDOW;
            double presence = Math.min(1, ticks / 3600.0);
            if (ticks >= 600 && lastSleep >= 0 && tick >= lastSleep && tick - lastSleep < WINDOW) {
                double sleepFreshness = 1 - (tick - lastSleep) / (double) WINDOW;
                return (0.65 * sleepFreshness + 0.35 * presence * freshness);
            }
            if (longVisits < 3 || ticks < 2400 || placed < 4) {
                return 0;
            }
            double construction = placed / Math.max(1.0, (double) placed + broken);
            return freshness * construction * (0.60 * presence + 0.40 * Math.min(1, longVisits / 5.0));
        }
    }

    static final class Profile implements INBTSerializable<CompoundTag> {
        final LinkedHashMap<Key, Cell> cells = new LinkedHashMap<>(16, 0.75f, true);
        final ArrayDeque<SpatialProfile.Visit> route = new ArrayDeque<>();
        Key current;
        Cell active;
        long entered;
        boolean staying;
        boolean sleeping;

        void observe(ResourceKey<Level> dimension, long chunk, long tick) {
            if (current == null || current.chunk() != chunk || !current.dimension().equals(dimension)) {
                current = new Key(dimension, chunk);
                active = touch(current, tick);
                entered = tick;
                staying = false;
                active.arrivals++;
                if (route.size() == MAX_ROUTE) {
                    route.removeFirst();
                }
                route.addLast(new SpatialProfile.Visit(dimension, chunk, tick));
            }
            active.ticks++;
            active.seen = tick;
            if (!staying && tick - entered >= MIN_STAY) {
                staying = true;
                if (active.lastLongVisit < 0 || tick - active.lastLongVisit >= RETURN_GAP) {
                    if (active.lastLongVisit >= 0 && tick - active.lastLongVisit >= WINDOW) {
                        active.longVisits = 0;
                    }
                    active.longVisits = Math.min(5, active.longVisits + 1);
                    active.lastLongVisit = tick;
                }
            }
        }

        void sleep(ResourceKey<Level> dimension, long chunk, long tick) {
            // The bed may cross a chunk boundary. Keep the occupied cell in the LRU.
            cells.get(current);
            touch(new Key(dimension, chunk), tick).lastSleep = tick;
        }

        void edit(ResourceKey<Level> dimension, long chunk, long tick, Activity delta) {
            if (current != null) {
                cells.get(current);
            }
            var cell = touch(new Key(dimension, chunk), tick);
            cell.placed += delta.placed();
            cell.broken += delta.broken();
        }

        void leave() {
            current = null;
            active = null;
            sleeping = false;
        }

        Cell touch(Key key, long tick) {
            var cell = cells.get(key);
            if (cell == null || tick - cell.seen >= WINDOW) {
                cell = new Cell();
                cells.put(key, cell);
                if (cells.size() > MAX_CELLS) {
                    cells.pollFirstEntry();
                }
            }
            cell.seen = tick;
            return cell;
        }

        @Override public CompoundTag serializeNBT(HolderLookup.Provider provider) {
            if (cells.isEmpty()) {
                return null;
            }
            var data = new CompoundTag();
            var storedCells = new ListTag();
            cells.forEach((key, cell) -> {
                var tag = position(key.dimension(), key.chunk(), cell.seen);
                tag.putLong("ticks", cell.ticks);
                tag.putInt("arrivals", cell.arrivals);
                tag.putLong("placed", cell.placed);
                tag.putLong("broken", cell.broken);
                tag.putInt("longVisits", cell.longVisits);
                tag.putLong("lastLongVisit", cell.lastLongVisit);
                tag.putLong("lastSleep", cell.lastSleep);
                storedCells.add(tag);
            });
            data.put("cells", storedCells);
            var storedRoute = new ListTag();
            route.forEach(visit -> storedRoute.add(position(visit.dimension(), visit.chunk(), visit.tick())));
            data.put("route", storedRoute);
            return data;
        }

        @Override public void deserializeNBT(HolderLookup.Provider provider, CompoundTag data) {
            cells.clear();
            route.clear();
            leave();
            var storedCells = data.getList("cells", Tag.TAG_COMPOUND);
            for (int i = 0; i < Math.min(storedCells.size(), MAX_CELLS); i++) {
                var tag = storedCells.getCompound(i);
                var key = key(tag);
                if (key != null) {
                    var cell = new Cell();
                    cell.seen = Math.max(0, tag.getLong("seen"));
                    cell.ticks = Math.max(0, tag.getLong("ticks"));
                    cell.arrivals = Math.max(0, tag.getInt("arrivals"));
                    cell.placed = Math.max(0, tag.getLong("placed"));
                    cell.broken = Math.max(0, tag.getLong("broken"));
                    cell.longVisits = Math.clamp(tag.getInt("longVisits"), 0, 5);
                    if (tag.contains("lastLongVisit", Tag.TAG_LONG)) {
                        cell.lastLongVisit = tag.getLong("lastLongVisit");
                    }
                    if (tag.contains("lastSleep", Tag.TAG_LONG)) {
                        cell.lastSleep = tag.getLong("lastSleep");
                    }
                    cells.put(key, cell);
                }
            }
            var storedRoute = data.getList("route", Tag.TAG_COMPOUND);
            for (int i = 0; i < Math.min(storedRoute.size(), MAX_ROUTE); i++) {
                var tag = storedRoute.getCompound(i);
                var key = key(tag);
                if (key != null) {
                    route.add(new SpatialProfile.Visit(key.dimension(), key.chunk(), tag.getLong("seen")));
                }
            }
        }

        private static CompoundTag position(ResourceKey<Level> dimension, long chunk, long tick) {
            var tag = new CompoundTag();
            tag.putString("dimension", dimension.location().toString());
            tag.putLong("chunk", chunk);
            tag.putLong("seen", tick);
            return tag;
        }

        private static Key key(CompoundTag tag) {
            var dimension = ResourceLocation.tryParse(tag.getString("dimension"));
            return dimension == null || !tag.contains("chunk", Tag.TAG_LONG)
                    ? null : new Key(ResourceKey.create(Registries.DIMENSION, dimension), tag.getLong("chunk"));
        }
    }

    void observe(ServerPlayer player, ResourceKey<Level> dimension, long chunk, long tick) {
        var profile = players.computeIfAbsent(player.getUUID(), ignored -> player.getData(ObservatoryData.PROFILE));
        profile.observe(dimension, chunk, tick);
        if (player.isSleeping()) {
            if (!profile.sleeping) {
                var bed = player.getSleepingPos();
                if (bed.isPresent()) {
                    profile.sleep(dimension, net.minecraft.world.level.ChunkPos.asLong(bed.get()), tick);
                    profile.sleeping = true;
                }
            }
        } else {
            profile.sleeping = false;
        }
    }

    void edit(ServerPlayer player, ResourceKey<Level> dimension, long chunk, long tick, Activity delta) {
        var profile = players.computeIfAbsent(player.getUUID(), ignored -> player.getData(ObservatoryData.PROFILE));
        profile.edit(dimension, chunk, tick, delta);
    }

    void leave(UUID player) {
        var profile = players.remove(player);
        if (profile != null) {
            profile.leave();
        }
    }

    SpatialProfile snapshot(UUID player, long tick) {
        var profile = players.get(player);
        if (profile == null) {
            return SpatialProfile.EMPTY;
        }
        return snapshot(profile, tick);
    }

    static SpatialProfile snapshot(Profile profile, long tick) {
        var cells = new ArrayList<SpatialProfile.Cell>(profile.cells.size());
        profile.cells.forEach((key, cell) -> {
            long age = tick - cell.seen;
            if (age >= 0 && age < WINDOW) {
                cells.add(new SpatialProfile.Cell(key.dimension(), key.chunk(), cell.ticks, cell.arrivals,
                        cell.placed, cell.broken, age, cell.confidence(tick)));
            }
        });
        return new SpatialProfile(cells, profile.route.stream().filter(v -> tick >= v.tick() && tick - v.tick() < WINDOW).toList());
    }
}
