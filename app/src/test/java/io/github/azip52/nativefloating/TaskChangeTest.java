package io.github.azip52.nativefloating;

import static io.github.azip52.nativefloating.TaskChange.Action.*;
import static io.github.azip52.nativefloating.TaskChange.State.*;
import static io.github.azip52.nativefloating.TaskChange.Step.*;
import static org.junit.Assert.*;

import org.junit.Test;

public class TaskChangeTest {
    @Test
    public void restoreTracksModeSeparatelyFromTheFirstPresentation() {
        TaskChange op = new TaskChange(179, RESTORE, 2000);
        assertEquals(WAIT, op.observe(NONE, BACKGROUND, 0));
        assertEquals(PRESENT, op.observe(NONE, FLOATING, 20));
        assertTrue(op.markModeConfirmed());
        assertEquals(PRESENT, op.observe(NONE, FLOATING, 69));
        assertFalse(op.markModeConfirmed());
    }

    @Test
    public void exchangeNeedsBothSidesEvenWhenNewTaskAppearsFirst() {
        TaskChange op = new TaskChange(1, CREATE, 2000);
        assertEquals(WAIT, op.observe(FLOATING, FLOATING, 11));
        assertEquals(WAIT, op.observe(FOREGROUND, FLOATING, 23));
        assertEquals(PRESENT, op.observe(BACKGROUND, FLOATING, 55));
    }

    @Test
    public void listTruncationIsNotRemoval() {
        TaskChange op = new TaskChange(2, MINIMIZE, 2000);
        assertEquals(WAIT, op.observe(UNKNOWN, NONE, 999));
        assertEquals(COMPLETE, op.observe(GONE, NONE, 1000));
    }

    @Test
    public void minimizeAndCloseRequireBackgroundButOnlyOneKeepsAnIcon() {
        for (TaskChange.Action action : new TaskChange.Action[] { MINIMIZE, CLOSE }) {
            TaskChange op = new TaskChange(3, action, 2000);
            assertEquals(WAIT, op.observe(FOREGROUND, NONE, 99));
            assertEquals(COMPLETE, op.observe(BACKGROUND, NONE, 101));
            assertEquals(action == MINIMIZE, op.docksSource());
        }
    }

    @Test
    public void maximizeWaitsForFocus() {
        TaskChange op = new TaskChange(4, MAXIMIZE, 2000);
        assertEquals(WAIT, op.observe(BACKGROUND, NONE, 99));
        assertEquals(COMPLETE, op.observe(FOREGROUND, NONE, 101));
    }

    @Test
    public void lostOwnershipIsNotSuccessfulMaximization() {
        TaskChange op = new TaskChange(5, MAXIMIZE, 2000);
        assertEquals(RELEASE, op.observe(GONE, NONE, 10));
        assertEquals(RELEASE, op.observe(EXTERNAL, NONE, 11));
    }

    @Test
    public void presentationTimeoutRollsBothTasksBackOnce() {
        TaskChange op = new TaskChange(5, RESTORE, 2000);
        assertEquals(PRESENT, op.observe(BACKGROUND, FLOATING, 1999));
        assertEquals(ROLLBACK, op.observe(BACKGROUND, FLOATING, 2000));
        op.beginRollback(4000);
        assertEquals(WAIT, op.observe(BACKGROUND, BACKGROUND, 2001));
        assertEquals(WAIT, op.observe(FLOATING, FLOATING, 2020));
        assertEquals(COMPLETE, op.observe(FLOATING, BACKGROUND, 2030));
        assertThrows(IllegalStateException.class, () -> op.beginRollback(6000));
    }

    @Test
    public void missingTargetReturnsToPreviousTask() {
        TaskChange op = new TaskChange(6, CREATE, 2000);
        assertEquals(ROLLBACK, op.observe(BACKGROUND, GONE, 20));
        op.beginRollback(2020);
        assertEquals(COMPLETE, op.observe(FLOATING, GONE, 45));
    }

    @Test
    public void uncertainSubmissionIsBoundedEvenWhenRollbackDoesNotSettle() {
        TaskChange op = new TaskChange(7, RESTORE, 2000);
        assertEquals(WAIT, op.observe(UNKNOWN, UNKNOWN, 1999));
        assertEquals(ROLLBACK, op.observe(UNKNOWN, UNKNOWN, 2000));
        op.beginRollback(4000);
        assertEquals(RELEASE, op.observe(UNKNOWN, UNKNOWN, 4000));
    }

    @Test
    public void failedExitDoesNotStartAnExchangeRollback() {
        TaskChange op = new TaskChange(8, CLOSE, 2000);
        assertEquals(RELEASE, op.observe(FLOATING, NONE, 2000));
        assertThrows(IllegalStateException.class, () -> op.beginRollback(4000));
    }
}
