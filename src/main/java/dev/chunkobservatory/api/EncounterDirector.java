package dev.chunkobservatory.api;

import java.util.LinkedHashMap;
import java.util.UUID;

/** Optional per-player pacing policy. The caller owns encounters, spawns and world edits. */
public final class EncounterDirector {
    public enum Phase { QUIET, OBSERVE, INVESTIGATE, AMBUSH, RETREAT }
    public record Input(double evidence, double health, boolean exposed, boolean shelter) {
        public Input {
            if (!Double.isFinite(evidence) || evidence < 0 || evidence > 1
                    || !Double.isFinite(health) || health < 0 || health > 1) {
                throw new IllegalArgumentException("Invalid encounter input");
            }
        }
    }

    private static final class State {
        double tension;
        long tick;
        long cooldown;
        int encounters;
    }

    private final LinkedHashMap<UUID, State> players = new LinkedHashMap<>(16, 0.75f, true);

    public Phase decide(UUID target, long now, Input input) {
        var state = players.get(target);
        if (state == null) {
            if (players.size() >= 256) {
                players.pollFirstEntry();
            }
            state = new State();
            state.tick = now - 20;
            players.put(target, state);
        }
        long elapsed = Math.clamp(now - state.tick, 0, 1200);
        state.tick = now;
        state.tension = Math.clamp(state.tension + elapsed / 200.0 * (input.evidence() - 0.4), 0, 1);
        if (input.health() < 0.25 || input.exposed() || now < state.cooldown) {
            return Phase.RETREAT;
        }
        if (input.evidence() < 0.15) {
            return Phase.QUIET;
        }
        if (state.tension > 0.78 && input.evidence() > 0.65 && !input.shelter()) {
            state.cooldown = now + 300 + Math.min(state.encounters++, 12) * 40L;
            state.tension *= 0.4;
            return Phase.AMBUSH;
        }
        return input.evidence() > 0.4 ? Phase.INVESTIGATE : Phase.OBSERVE;
    }
}
