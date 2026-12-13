package dev.chunkobservatory;

import com.mojang.brigadier.arguments.BoolArgumentType;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import dev.chunkobservatory.RegionStore.Chunk;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import dev.chunkobservatory.api.Evidence;
import dev.chunkobservatory.api.Observatory;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.VanillaGameEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@Mod("chunkobservatory")
public final class ChunkObservatory {
    private static final Map<MinecraftServer, ObservatoryRuntime> RUNTIMES = new ConcurrentHashMap<>();
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int SAVE_INTERVAL = 600;
    private static final int FIELD_INTERVAL = 20;
    private static final Activity PLACEMENT = new Activity(0, 1, 0);
    private static final Activity BREAK = new Activity(0, 0, 1);
    private final Map<ResourceKey<Level>, String> dimensionNames = new HashMap<>();
    private ActivityTracker tracker;
    private ObservatoryRuntime runtime;
    private int ticksSinceCheck;

    public ChunkObservatory(IEventBus modBus, net.neoforged.fml.ModContainer container) {
        this();
        ObservatoryData.ATTACHMENTS.register(modBus);
        container.registerConfig(net.neoforged.fml.config.ModConfig.Type.COMMON, ObservatoryConfig.SPEC);
    }

    ChunkObservatory() {
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::starting);
        bus.addListener(this::stopping);
        bus.addListener(this::tick);
        bus.addListener(EventPriority.HIGHEST, (ServerTickEvent.Pre event) -> {
            if (runtime != null) {
                runtime.beginServerTick();
            }
        });
        bus.addListener(this::logout);
        bus.addListener(this::playerClone);
        bus.addListener(this::worldSave);
        bus.addListener(this::entityLeave);
        bus.addListener(this::levelUnload);
        // Shared driver chunk lookups never outlive the tick or the chunk, runtime or not. LOWEST runs
        // after other mods' end-of-tick listeners that may advance drivers themselves.
        bus.addListener(EventPriority.LOWEST, (ServerTickEvent.Post event) -> dev.chunkobservatory.api.Movement.releaseChunks());
        bus.addListener((ChunkEvent.Unload event) -> {
            if (event.getLevel() instanceof ServerLevel) {
                dev.chunkobservatory.api.Movement.releaseChunks();
            }
        });
        bus.addListener(EventPriority.LOWEST, this::signal);
        bus.addListener(this::commands);
        bus.addListener(EventPriority.LOWEST, this::place);
        bus.addListener(EventPriority.LOWEST, this::breakBlock);
    }

    private void starting(ServerAboutToStartEvent event) {
        var root = event.getServer().getWorldPath(LevelResource.ROOT).resolve("chunk_observatory");
        tracker = new ActivityTracker(new RegionStore(root), LOGGER::error);
        runtime = new ObservatoryRuntime(event.getServer(), tracker, LOGGER::error);
        RUNTIMES.put(event.getServer(), runtime);
        if (ObservatoryConfig.SPEC.isLoaded()) {
            ObservatoryConfig.apply(runtime, LOGGER::error);
        } else {
            LOGGER.warn("Chunk Observatory config not loaded; using built-in scheduler defaults");
        }
        ticksSinceCheck = 0;
    }

    public static Observatory api(MinecraftServer server) {
        var active = RUNTIMES.get(server);
        if (active == null || !server.isSameThread()) {
            throw new IllegalStateException("Observatory requires the active server thread");
        }
        return active;
    }

    private void stopping(ServerStoppingEvent event) {
        dev.chunkobservatory.api.Movement.releaseChunks();
        if (runtime != null) {
            RUNTIMES.remove(event.getServer());
            runtime.close();
            runtime = null;
        }
        if (tracker != null) {
            tracker.close();
            tracker = null;
        }
        dimensionNames.clear();
    }

    private void tick(ServerTickEvent.Post event) {
        if (tracker == null) {
            return;
        }
        tracker.beginTick();
        runtime.tick++;
        long worldTick = event.getServer().overworld().getGameTime();
        for (ServerPlayer player : event.getServer().getPlayerList().getPlayers()) {
            if (eligible(player)) {
                tracker.observe(player.getUUID(), dimension(player.serverLevel()), player.chunkPosition().toLong());
                runtime.recent.observe(player, player.serverLevel().dimension(), player.chunkPosition().toLong(), worldTick);
                if (Math.floorMod(runtime.tick + player.getUUID().hashCode(), FIELD_INTERVAL) == 0) {
                    runtime.presence(player, FIELD_INTERVAL, worldTick);
                }
            } else {
                tracker.leave(player.getUUID());
                runtime.recent.leave(player.getUUID());
            }
        }
        try {
            runtime.runTick();
        } finally {
            // Drivers share this tick's chunk lookups; no chunk reference outlives the tick.
            dev.chunkobservatory.api.Movement.releaseChunks();
        }
        if (++ticksSinceCheck >= SAVE_INTERVAL) {
            ticksSinceCheck = 0;
            tracker.flush();
        }
    }

    private void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (tracker != null && event.getEntity() instanceof ServerPlayer player) {
            tracker.leave(player.getUUID());
            runtime.recent.leave(player.getUUID());
        }
    }

    private void playerClone(PlayerEvent.Clone event) {
        if (runtime != null) {
            runtime.recent.leave(event.getOriginal().getUUID());
        }
    }

    private void entityLeave(EntityLeaveLevelEvent event) {
        if (runtime != null && event.getLevel() instanceof ServerLevel && event.getEntity() instanceof Mob mob) {
            runtime.detach(mob);
        }
    }

    private void levelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel) {
            dev.chunkobservatory.api.Movement.releaseChunks();
        }
        if (runtime != null && event.getLevel() instanceof ServerLevel level) {
            runtime.unload(level);
        }
    }

    private void signal(VanillaGameEvent event) {
        if (runtime == null || !runtime.hasAgents() || event.isCanceled()
                || !(event.getLevel() instanceof ServerLevel level) || !(event.getCause() instanceof ServerPlayer player)
                || !eligible(player)) {
            return;
        }
        var type = event.getVanillaEvent();
        if (type.equals(GameEvent.STEP)) {
            if (level.getGameTime() % 4 == 0) {
                runtime.signal(level, player.getUUID(), event.getEventPosition(), Evidence.Sense.TRAIL, 12);
            }
            runtime.signal(level, player.getUUID(), event.getEventPosition(), Evidence.Sense.VIBRATION, 12);
        } else if (type.equals(GameEvent.BLOCK_PLACE) || type.equals(GameEvent.BLOCK_DESTROY)
                || type.equals(GameEvent.PROJECTILE_LAND) || type.equals(GameEvent.ENTITY_DAMAGE)
                || type.equals(GameEvent.BLOCK_OPEN) || type.equals(GameEvent.BLOCK_CLOSE)) {
            runtime.signal(level, player.getUUID(), event.getEventPosition(), Evidence.Sense.HEARING, 24);
        }
    }

    private void worldSave(LevelEvent.Save event) {
        if (tracker != null && event.getLevel() instanceof ServerLevel level && level.dimension().equals(Level.OVERWORLD)) {
            tracker.flush();
        }
    }

    private static boolean eligible(ServerPlayer player) {
        return !player.isSpectator() && !(player instanceof FakePlayer);
    }

    private String dimension(ServerLevel level) {
        return dimensionNames.computeIfAbsent(level.dimension(), key -> key.location().toString());
    }

    private void place(BlockEvent.EntityPlaceEvent event) {
        if (tracker == null || event.isCanceled() || !(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof ServerPlayer player) || !eligible(player)) {
            return;
        }
        if (event instanceof BlockEvent.EntityMultiPlaceEvent multi) {
            var positions = new HashSet<BlockPos>();
            for (BlockSnapshot snapshot : multi.getReplacedBlockSnapshots()) {
                if (positions.add(snapshot.getPos())) {
                    recordPlacement(level, player, snapshot);
                }
            }
        } else {
            recordPlacement(level, player, event.getBlockSnapshot());
        }
    }

    private void recordPlacement(ServerLevel level, ServerPlayer player, BlockSnapshot snapshot) {
        var current = snapshot.getCurrentState();
        if (!current.isAir() && current.getBlock() != snapshot.getState().getBlock()) {
            record(level, player, snapshot.getPos(), PLACEMENT);
        }
    }

    private void breakBlock(BlockEvent.BreakEvent event) {
        if (tracker != null && !event.isCanceled() && !event.getState().isAir() && event.getLevel() instanceof ServerLevel level
                && event.getPlayer() instanceof ServerPlayer player && eligible(player)) {
            record(level, player, event.getPos(), BREAK);
        }
    }

    private void record(ServerLevel level, ServerPlayer player, BlockPos pos, Activity activity) {
        long chunk = ChunkPos.asLong(pos);
        tracker.add(player.getUUID(), new Chunk(dimension(level), chunk), activity);
        long now = level.getServer().overworld().getGameTime();
        runtime.recent.edit(player, level.dimension(), chunk, now, activity);
        runtime.edit(level, chunk, player, now);
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(literal("chunkobservatory")
                .requires(source -> source.hasPermission(2))
                .then(literal("status").executes(ctx -> {
                    var stats = api(ctx.getSource().getServer()).stats();
                    ctx.getSource().sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                            "IA | Agentes: %d | Callbacks: %d | Último tick: %.3f ms | Ticks com fila: %d | Paths em fila: %d | Rejeitados: %d",
                            stats.agents(), stats.callbacks(), stats.nanos() / 1_000_000.0, stats.deferredTicks(),
                            stats.queuedRoutes(), stats.rejectedRoutes())), false);
                    return 1;
                }))
                .then(literal("profile").then(argument("uuid", UuidArgument.uuid()).executes(ctx ->
                        showProfile(ctx.getSource(), UuidArgument.getUuid(ctx, "uuid")))))
                .then(literal("budget").then(argument("micros", integer(50, 10000))
                        .then(argument("callbacks", integer(1, 2048)).executes(ctx -> {
                            api(ctx.getSource().getServer()).limits(new Observatory.Limits(
                                    getInteger(ctx, "micros") * 1000L, getInteger(ctx, "callbacks")));
                            ctx.getSource().sendSuccess(() -> Component.literal("Orçamento de IA atualizado."), false);
                            return 1;
                        }))))
                .then(literal("agents").executes(ctx -> {
                    var capacity = api(ctx.getSource().getServer()).capacity();
                    ctx.getSource().sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                            "IA | Registrados: %d/%d | Atendidos no último tick: %d | Aguardando: %d | Maior espera: %d ticks | Callbacks: %.0f%% | Orçamento: %.0f%%%s",
                            capacity.registered(), capacity.maxAgents(), capacity.served(), capacity.waiting(),
                            capacity.oldestWait(), capacity.callbackUse() * 100, capacity.budgetUse() * 100,
                            capacity.degraded() ? " | Degradado" : "")), false);
                    return 1;
                }).then(argument("max", integer(1, Observatory.MAX_AGENTS_CEILING)).executes(ctx -> {
                    int max = getInteger(ctx, "max");
                    api(ctx.getSource().getServer()).maxAgents(max);
                    ctx.getSource().sendSuccess(() -> Component.literal("Limite de agentes registrados: " + max + "."), false);
                    return 1;
                })))
                .then(literal("degradation").then(argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                    boolean enabled = BoolArgumentType.getBool(ctx, "enabled");
                    api(ctx.getSource().getServer()).degradation(enabled);
                    ctx.getSource().sendSuccess(() -> Component.literal(enabled
                            ? "Degradação sob sobrecarga ativada." : "Degradação sob sobrecarga desativada."), false);
                    return 1;
                }))));
        var currentPlayer = argument("uuid", UuidArgument.uuid())
                .executes(ctx -> query(ctx.getSource(), sourceChunk(ctx.getSource()), UuidArgument.getUuid(ctx, "uuid")));
        var playerAtCoordinates = argument("uuid", UuidArgument.uuid())
                .executes(ctx -> query(ctx.getSource(),
                        new ChunkPos(getInteger(ctx, "chunkX"), getInteger(ctx, "chunkZ")),
                        UuidArgument.getUuid(ctx, "uuid")));
        var coordinates = argument("chunkZ", integer())
                .executes(ctx -> query(ctx.getSource(), new ChunkPos(getInteger(ctx, "chunkX"), getInteger(ctx, "chunkZ")), null))
                .then(literal("player").then(playerAtCoordinates));
        event.getDispatcher().register(literal("chunkactivity")
                .requires(source -> source.hasPermission(2))
                .executes(ctx -> query(ctx.getSource(), sourceChunk(ctx.getSource()), null))
                .then(literal("player").then(currentPlayer))
                .then(literal("at").then(argument("chunkX", integer()).then(coordinates))));
    }

    private int showProfile(CommandSourceStack source, UUID player) {
        var profile = api(source.getServer()).recent(player);
        var residence = profile.likelyResidence();
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "Perfil | %d chunks recentes | %d transições", profile.cells().size(), profile.route().size())), false);
        if (residence != null) {
            var chunk = new ChunkPos(residence.chunk());
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "Residência provável | %s %s | confiança %.0f%% | %d chunks no território (200+ ticks)",
                    residence.dimension().location(), chunk, residence.residenceConfidence() * 100,
                    profile.territory(200).size())), false);
        } else {
            source.sendSuccess(() -> Component.literal("O perfil ainda não indica uma residência provável."), false);
        }
        return 1;
    }

    private static ChunkPos sourceChunk(CommandSourceStack source) {
        return new ChunkPos(BlockPos.containing(source.getPosition()));
    }

    private int query(CommandSourceStack source, ChunkPos pos, UUID player) {
        if (tracker == null) {
            source.sendFailure(Component.literal("O rastreador de atividade está indisponível."));
            return 0;
        }
        String dimension = dimension(source.getLevel());
        var result = tracker.query(new Chunk(dimension, pos.toLong()), player);
        if (result == null) {
            source.sendFailure(Component.literal("Já existe uma consulta de atividade em andamento."));
            return 0;
        }
        result.whenComplete((activity, error) -> source.getServer().execute(() -> {
            if (error != null) {
                LOGGER.error("Falha na consulta de atividade em {} {}", dimension, pos, error);
                source.sendFailure(Component.literal("Falha na leitura da atividade. Consulte o log do servidor."));
                return;
            }
            String label = player == null ? "total" : player.toString();
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "%s [%d, %d] (%s) | Presença: %d ticks (%.2f s a 20 TPS) | Colocados: %d | Quebrados: %d",
                    dimension, pos.x, pos.z, label, activity.ticks(), activity.ticks() / 20.0,
                    activity.placed(), activity.broken())), false);
        }));
        return 1;
    }
}
