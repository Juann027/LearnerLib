package dev.chunkobservatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Leadership, rally points, calls for help, stable role slots and group positions. */
class CollectiveTest {
    static Squad.Member member(Squad squad, Vec3 at) {
        return squad.join(UUID.randomUUID(), () -> at);
    }

    @Test void leadershipPassesOnWithoutMessages() {
        var squad = new Squad(Squad.Settings.DEFAULT);
        var a = member(squad, Vec3.ZERO);
        var b = member(squad, new Vec3(3, 0, 0));
        var c = member(squad, new Vec3(6, 0, 0));
        assertTrue(a.isLeader());
        assertEquals(a.id(), c.leader());
        assertFalse(b.rally(new BlockPos(10, 64, 10), 0, 100), "only the leader sets the rally point");
        assertTrue(a.rally(new BlockPos(10, 64, 10), 0, 100));
        assertEquals(new BlockPos(10, 64, 10), c.rally(50));
        assertNull(c.rally(100), "rally points expire");
        a.rally(new BlockPos(1, 64, 1), 100, 100);
        a.leave();
        assertTrue(b.isLeader(), "the next member leads at once");
        assertEquals(new Vec3(3, 0, 0), c.leaderPosition());
        assertNull(c.rally(110), "a departed leader's rally point is cleared");
    }

    @Test void callsForHelpAreRangedOrderedAndBounded() {
        var squad = new Squad(new Squad.Settings(16, 32, Squad.Sharing.FULL));
        var helper = member(squad, Vec3.ZERO);
        var near = member(squad, new Vec3(5, 0, 0));
        var urgent = member(squad, new Vec3(8, 0, 0));
        var far = member(squad, new Vec3(100, 0, 0));
        var threat = UUID.randomUUID();
        near.distress(new Vec3(5, 0, 0), threat, 0.3, 0, 100);
        urgent.distress(new Vec3(8, 0, 0), threat, 0.9, 0, 100);
        far.distress(new Vec3(100, 0, 0), null, 1.0, 0, 100);
        var calls = helper.calls(10);
        assertEquals(2, calls.size(), "calls beyond the board's range do not arrive");
        assertEquals(urgent.id(), calls.get(0).from());
        assertEquals(threat, calls.get(0).threat());
        assertTrue(near.calls(10).stream().noneMatch(call -> call.from().equals(near.id())), "no echo to the caller");
        urgent.calm();
        assertEquals(1, helper.calls(10).size());
        assertEquals(0, helper.calls(100).size(), "calls expire");
        var big = new Squad(new Squad.Settings(64, 64, Squad.Sharing.FULL));
        var listener = member(big, Vec3.ZERO);
        for (int i = 0; i < 40; i++) {
            member(big, Vec3.ZERO).distress(Vec3.ZERO, null, 0.5, 0, 100);
        }
        assertEquals(Squad.DISTRESS, listener.calls(1).size());
    }

    @Test void roleSlotsAreDistinctAndStable() {
        var squad = new Squad(Squad.Settings.DEFAULT);
        var a = member(squad, Vec3.ZERO);
        var b = member(squad, Vec3.ZERO);
        var c = member(squad, Vec3.ZERO);
        assertTrue(a.claim("ring", 3, 0, 100));
        assertTrue(b.claim("ring", 3, 0, 100));
        assertTrue(c.claim("ring", 3, 0, 100));
        assertEquals(0, a.slot("ring", 1));
        assertEquals(1, b.slot("ring", 1));
        assertEquals(2, c.slot("ring", 1));
        a.unclaim("ring");
        assertTrue(c.claim("ring", 3, 10, 100));
        assertEquals(2, c.slot("ring", 10), "renewing keeps the slot");
        var d = member(squad, Vec3.ZERO);
        assertTrue(d.claim("ring", 3, 10, 100));
        assertEquals(0, d.slot("ring", 10), "the freed slot is reused");
        assertEquals(-1, a.slot("ring", 10));
    }

    @Test void ringAndFormationPoints() {
        var target = new Vec3(0, 64, 0);
        var first = Tactics.ringPoint(target, new Vec3(10, 64, 0), 0, 4, 3);
        assertEquals(3, first.x, 1e-9);
        var opposite = Tactics.ringPoint(target, new Vec3(10, 64, 0), 2, 4, 3);
        assertEquals(-3, opposite.x, 1e-9);
        var leader = new Vec3(0, 64, 0);
        var heading = new Vec3(0, 0, 1);
        assertEquals(leader, Tactics.formationPoint(leader, heading, 0, 2, Tactics.Formation.WEDGE));
        var column = Tactics.formationPoint(leader, heading, 2, 2, Tactics.Formation.COLUMN);
        assertEquals(-4, column.z, 1e-9);
        var left = Tactics.formationPoint(leader, heading, 1, 2, Tactics.Formation.LINE);
        var right = Tactics.formationPoint(leader, heading, 2, 2, Tactics.Formation.LINE);
        assertEquals(-left.x, right.x, 1e-9);
        assertEquals(0, left.z, 1e-9);
    }
}
