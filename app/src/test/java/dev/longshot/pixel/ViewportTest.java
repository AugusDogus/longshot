package dev.longshot.pixel;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class ViewportTest {
    private final Viewport.Anchor first = anchor("First"), second = anchor("Second"),
            third = anchor("Third"), fourth = anchor("Fourth");

    private Viewport.Anchor anchor(String label) {
        return new Viewport.Anchor(null, label, label, 0, 140, 68);
    }
    private Viewport at(Map<Viewport.Anchor, Integer> tops) { return new Viewport(null, tops); }

    @Test public void twoMovingRowsAgreeWhilePinnedItemStaysStill() {
        var before = at(Map.of(first, 30, second, 280, third, 490));
        var after = at(Map.of(first, 30, second, 150, third, 360));
        assertEquals(new Viewport.Distance(130, 2, 130), before.childDistance(after));
    }
    @Test public void repeatedObservationsAtOnePositionAreInsufficient() {
        var before = at(Map.of(first, 280, second, 280));
        var after = at(Map.of(first, 150, second, 150));
        assertEquals(Viewport.Missing.INSTANCE, before.childDistance(after));
    }
    @Test public void roundingOnePixelApartStillAgreesOnTheMoreCommonShift() {
        var before = at(Map.of(first, 1000, second, 1300, third, 1600, fourth, 1900));
        var after = at(Map.of(first, 235, second, 535, third, 834, fourth, 1135));
        assertEquals(new Viewport.Distance(765, 3, 766), before.childDistance(after));
    }
    @Test public void twoPositionsOnePixelApartAreEnough() {
        var before = at(Map.of(first, 1000, second, 1300));
        var after = at(Map.of(first, 235, second, 534));
        assertEquals(new Viewport.Distance(765, 1, 766), before.childDistance(after));
    }
    @Test public void shiftsSpreadOverTwoPixelsConflict() {
        var before = at(Map.of(first, 1000, second, 1300, third, 1600));
        var after = at(Map.of(first, 235, second, 534, third, 833));
        assertEquals(Viewport.Conflict.INSTANCE, before.childDistance(after));
    }
    @Test public void incompatibleGroupsHaveNoSingleDisplacement() {
        var before = at(Map.of(first, 100, second, 200, third, 450, fourth, 670));
        var after = at(Map.of(first, 80, second, 180, third, 340, fourth, 560));
        assertEquals(Viewport.Conflict.INSTANCE, before.childDistance(after));
    }

    @Test public void canIgnoreSmallDriftInPinnedChromeWhenCorroboratingAPageShift() {
        var before = at(Map.of(first, 1803, second, 1600, third, 2039, fourth, 2016));
        var after = at(Map.of(first, 1095, second, 893, third, 2037, fourth, 2014));
        assertEquals(Viewport.Conflict.INSTANCE, before.childDistance(after));
        assertEquals(new Viewport.Distance(707, 1, 708), before.childDistance(after, 4));
    }

    private Viewport.Anchor row(String id, String label) {
        return new Viewport.Anchor(null, label, id, 0, 140, 68);
    }

    @Test public void rowsWithoutIdsAreTrackedByTheirText() {
        var alice = row(null, "Alice"); var bob = row(null, "Bob"); var cara = row(null, "Cara");
        var before = at(Map.of(alice, 300, bob, 700, cara, 1100));
        var after = at(Map.of(alice, 100, bob, 500, cara, 900));
        assertEquals(new Viewport.Distance(200, 3, 200), before.childDistance(after));
    }
    @Test public void identicalRowsWithoutNodeIdentityAreNotGuessed() {
        // Without their nodes, the Reply buttons of every row are one key that keeps one position.
        var reply = row(null, "Reply");
        var before = at(Map.of(reply, 280));
        var after = at(Map.of(reply, 150));
        assertEquals(Viewport.Missing.INSTANCE, before.childDistance(after));
    }
    @Test public void recycledRowsThatNowShowOtherItemsAreIgnoredWhileTheRestAgree() {
        // Each row keeps its node ID. The first row now shows a different person, lower in the list.
        var before = at(Map.of(row("row-1", "Alice"), 300, row("row-2", "Bob"), 900, row("row-3", "Cara"), 1500));
        var after = at(Map.of(row("row-1", "Dan"), 1400, row("row-2", "Bob"), 200, row("row-3", "Cara"), 800));
        assertEquals(new Viewport.Distance(700, 2, 700), before.childDistance(after));
    }
    @Test public void recycledRowsWithIdenticalLabelsMoveDownAndAreIgnored() {
        var before = at(Map.of(row("row-1", "Reply"), 300, row("row-2", "Reply"), 600, row("row-3", "Reply"), 900, row("row-4", "Reply"), 1200));
        var after = at(Map.of(row("row-1", "Reply"), 800, row("row-2", "Reply"), 1100, row("row-3", "Reply"), 200, row("row-4", "Reply"), 500));
        assertEquals(new Viewport.Distance(700, 2, 700), before.childDistance(after));
    }
    @Test public void oneRowThatJumpedFarDoesNotOverruleTwoThatAgree() {
        var before = at(Map.of(first, 100, second, 300, third, 500));
        var after = at(Map.of(first, 1700, second, 100, third, 300));
        assertEquals(new Viewport.Distance(200, 2, 200), before.childDistance(after));
    }
    @Test public void rowsPushedDownByItemsInsertedAboveAreNotTreatedAsScrolling() {
        var before = at(Map.of(first, 300, second, 700, third, 1100));
        var after = at(Map.of(first, 900, second, 1300, third, 1100));
        assertEquals(Viewport.Missing.INSTANCE, before.childDistance(after));
        // Only one row was pushed down; the rest scrolled normally.
        var partly = at(Map.of(first, 300, second, 700, third, 1100));
        var partlyAfter = at(Map.of(first, 100, second, 760, third, 900));
        assertEquals(new Viewport.Distance(200, 2, 200), partly.childDistance(partlyAfter));
    }
}
