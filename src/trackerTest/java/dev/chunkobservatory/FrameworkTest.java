package dev.chunkobservatory;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.EncounterDirector;
import dev.chunkobservatory.api.Evidence;
import dev.chunkobservatory.api.Goap;
import dev.chunkobservatory.api.RouteSearch;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

final class FrameworkTest {
    static void run() {
        planner();
        routes();
        weightedRoutes();
        memory();
        interrupt();
        resumePatrol();
        director();
        System.out.println("OK: GOAP, A*, snapshot, memória, interrupção e diretor.");
    }

    private static void planner() {
        var observe = new Goap.Step("observe", 0, 0, 1, 0, 2);
        var move = new Goap.Step("move", 1, 0, 2, 0, 1);
        var rush = new Goap.Step("rush", 0, 0, 2, 0, 8);
        var search = new Goap.Search(0, 2, 0, List.of(rush, move, observe), 16);
        verify(search.advance(1) == Goap.Result.SEARCHING);
        verify(search.advance(8) == Goap.Result.FOUND);
        verify(search.plan().equals(List.of(observe, move)));
        verify(new Goap.Search(0, 2, 0, List.of(move), 3).advance(10) == Goap.Result.UNREACHABLE);
        verify(new Goap.Search(0, 2, 0, List.of(observe), 1).advance(10) == Goap.Result.LIMIT);
    }

    private static void routes() {
        byte[] cells = {1, 0, 1, 1, 1, 1};
        var grid = new RouteSearch.Grid(BlockPos.ZERO, 3, 1, 2, cells);
        cells[1] = 1;
        grid.costs()[5] = 0;
        var search = new RouteSearch(RouteSearch.Mode.GROUND, BlockPos.ZERO, new BlockPos(2, 0, 0), grid::cost, 20);
        verify(search.advance(1) == RouteSearch.Status.SEARCHING);
        verify(search.advance(20) == RouteSearch.Status.FOUND);
        verify(search.path().equals(List.of(new BlockPos(0, 0, 1), new BlockPos(1, 0, 1),
                new BlockPos(2, 0, 1), new BlockPos(2, 0, 0))));
        var blocked = new RouteSearch(RouteSearch.Mode.FLY, BlockPos.ZERO, new BlockPos(0, 1, 0), grid::cost, 20);
        verify(blocked.advance(20) == RouteSearch.Status.UNREACHABLE);
    }

    private static void weightedRoutes() {
        byte[] costs = {1, 10, 10, 1, 1, 1, 1, 1};
        var ground = new RouteSearch.Grid(BlockPos.ZERO, 4, 1, 2, costs);
        var end = new BlockPos(3, 0, 0);
        var route = new RouteSearch(RouteSearch.Mode.GROUND, BlockPos.ZERO, end, ground::cost, 32);
        verify(route.advance(32) == RouteSearch.Status.FOUND);
        verify(route.path().stream().mapToInt(ground::cost).sum() == 5);
        verify(route.path().getLast().equals(end));

        var water = new RouteSearch.Grid(BlockPos.ZERO, 1, 3, 1, new byte[] {1, 1, 1});
        var swim = new RouteSearch(RouteSearch.Mode.SWIM, BlockPos.ZERO, BlockPos.ZERO.above(2),
                water::cost, 8);
        verify(swim.advance(8) == RouteSearch.Status.FOUND);
        verify(swim.path().equals(List.of(BlockPos.ZERO.above(), BlockPos.ZERO.above(2))));

        var oneWay = new RouteSearch(RouteSearch.Mode.SWIM, BlockPos.ZERO, BlockPos.ZERO.above(2),
                water::cost, (from, to) -> to.getY() < from.getY(), 8);
        verify(oneWay.advance(8) == RouteSearch.Status.UNREACHABLE);
    }

    private static void memory() {
        var subject = new UUID(0, 1);
        var observation = new Evidence.Observation(subject, Evidence.Sense.VISION,
                Vec3.ZERO, new Vec3(1, 0, 0), 10, 30, 1);
        var memory = new Evidence();
        memory.remember(observation);
        verify(memory.last(subject, 25).confidence(25) == 0.5);
        verify(memory.last(subject, 40) == null);
        verify(Evidence.load(memory.save(20), 20).last(subject, 20).predict(100).x == 20);
        verify(Evidence.load(memory.save(20), 41).last(subject, 41) == null);
        var key = new Cognition.Key<>("target", UUID.class);
        var board = new Cognition.Blackboard();
        board.set(key, subject, 2);
        verify(board.get(key, 1).equals(subject) && board.get(key, 2) == null);
    }

    private static void interrupt() {
        var history = new ArrayList<String>();
        var first = action("first", history);
        var second = action("second", history);
        var utility = Cognition.utility(List.of(new Cognition.Choice<Integer>(x -> 2, first),
                new Cognition.Choice<Integer>(x -> x, second)), 1);
        utility.tick(0);
        utility.tick(3);
        utility.tick(4);
        utility.stop(4);
        verify(history.equals(List.of("first", "first", "stop first", "second", "stop second")));
    }

    private static void resumePatrol() {
        var history = new ArrayList<String>();
        Cognition.Action<Integer> chooseWaypoint = phase -> {
            history.add("choose waypoint");
            return Cognition.Status.SUCCESS;
        };
        var patrol = Cognition.sequence(List.of(chooseWaypoint, action("walk", history)));
        var guarded = Cognition.when(phase -> phase == 0, patrol);
        var program = Cognition.stateMachine(phase -> phase,
                java.util.Map.of(0, guarded, 1, action("follow", history)));
        verify(program.tick(0) == Cognition.Status.RUNNING);
        verify(program.tick(0) == Cognition.Status.RUNNING);
        verify(program.tick(1) == Cognition.Status.RUNNING);
        verify(program.tick(2) == Cognition.Status.FAILURE);
        verify(program.tick(0) == Cognition.Status.RUNNING);
        program.stop(0);
        verify(history.equals(List.of("choose waypoint", "walk", "walk", "stop walk",
                "follow", "stop follow", "choose waypoint", "walk", "stop walk")));
    }

    private static Cognition.Action<Integer> action(String name, List<String> history) {
        return new Cognition.Action<>() {
            @Override public Cognition.Status tick(Integer value) {
                history.add(name);
                return Cognition.Status.RUNNING;
            }

            @Override public void stop(Integer value) {
                history.add("stop " + name);
            }
        };
    }

    private static void director() {
        var director = new EncounterDirector();
        var target = new UUID(0, 2);
        var input = new EncounterDirector.Input(1, 1, false, false);
        verify(director.decide(target, 20, input) == EncounterDirector.Phase.INVESTIGATE);
        verify(director.decide(target, 340, input) == EncounterDirector.Phase.AMBUSH);
        verify(director.decide(target, 341, input) == EncounterDirector.Phase.RETREAT);
    }

    private static void verify(boolean condition) {
        if (!condition) {
            throw new AssertionError("Falha em " + StackWalker.getInstance().walk(frames -> frames.skip(1).findFirst().orElseThrow()));
        }
    }
}
