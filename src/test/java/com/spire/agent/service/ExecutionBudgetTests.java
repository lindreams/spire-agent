package com.spire.agent.service;

import com.spire.agent.service.ExecutionBudget.Limits;
import com.spire.agent.service.ExecutionBudget.Snapshot;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static com.spire.agent.service.ExecutionBudget.Decision.*;
import static com.spire.agent.service.ExecutionBudget.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

class ExecutionBudgetTests {
    private static void startRound(ExecutionBudget budget) {
        assertEquals(ALLOW, budget.beginModel(ASK));
        assertEquals(ALLOW, budget.beginRound());
    }

    @Test
    void invalidLimitsAreRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new Limits(0, 4, 9, 4));
        assertThrows(IllegalArgumentException.class, () -> new Limits(5, -1, 9, 4));
        assertThrows(IllegalArgumentException.class, () -> new Limits(5, 4, -1, 4));
        assertThrows(IllegalArgumentException.class, () -> new Limits(5, 4, 9, 0));
        assertThrows(IllegalArgumentException.class, () -> new Limits(5, 4, 9, 4, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new Limits(5, 4, 9, 4, 10, -1));
        assertThrows(IllegalArgumentException.class, () -> new Limits(5, 4, 9, 4, 10, 11));
    }

    @Test
    void synthesisOnlyConfigurationsStillAllowExactlyOneRequest() {
        for (var limits : new Limits[]{new Limits(1, 4, 9, 4), new Limits(5, 0, 9, 4),
                new Limits(5, 4, 0, 4)}) {
            var budget = new ExecutionBudget(limits);
            assertNotEquals(ALLOW, budget.beginModel(ASK));
            assertEquals(ALLOW, budget.beginModel(FINAL));
            assertEquals(FINAL_ALREADY_STARTED, budget.beginModel(FINAL));
            assertEquals(FINAL_ALREADY_STARTED, budget.beginModel(ASK));
            assertEquals(FINAL_ALREADY_STARTED, budget.beginRound());
            assertEquals(FINAL_ALREADY_STARTED, budget.tryStartCall(1, 0));
            assertEquals(new Snapshot(1, 0, 0, 0, 1), budget.snapshot());
        }
    }

    @Test
    void reuseOnlyBatchesCountAgainstRoundsButNotExecutions() {
        var budget = new ExecutionBudget(new Limits(6, 2, 9, 4));
        startRound(budget);
        startRound(budget);
        assertEquals(ROUND_CAP, budget.beginModel(ASK));
        assertEquals(ROUND_CAP, budget.beginRound());
        assertEquals(ALLOW, budget.beginModel(FINAL));
        assertEquals(new Snapshot(3, 2, 0, 0, 1), budget.snapshot());
    }

    @Test
    void partialBatchResetsRoundQuotaAndTotalCapWinsTies() {
        var budget = new ExecutionBudget(new Limits(5, 4, 4, 2));
        startRound(budget);
        assertEquals(ALLOW, budget.tryStartCall(1, 0));
        assertEquals(ALLOW, budget.tryStartCall(1, 2)); // ordinal 1 reused
        assertEquals(PER_ROUND_CAP, budget.tryStartCall(1, 3));
        startRound(budget);
        assertEquals(new Snapshot(2, 2, 2, 0, 0), budget.snapshot());
        assertEquals(ALLOW, budget.tryStartCall(2, 0));
        assertEquals(ALLOW, budget.tryStartCall(2, 1));
        assertEquals(TOTAL_CALL_CAP, budget.tryStartCall(2, 2));
        assertEquals(TOTAL_CALL_CAP, budget.beginModel(ASK));
        assertEquals(ALLOW, budget.beginModel(FINAL));
        assertEquals(new Snapshot(3, 2, 4, 2, 1), budget.snapshot());
    }

    @Test
    void duplicateAndStaleOperationsCannotChargeOrResetCounters() {
        var budget = new ExecutionBudget(Limits.defaults());
        assertEquals(OUT_OF_SEQUENCE, budget.beginRound());
        assertEquals(OUT_OF_SEQUENCE, budget.tryStartCall(0, 0));
        assertEquals(ALLOW, budget.beginModel(ASK));
        assertEquals(OUT_OF_SEQUENCE, budget.beginModel(ASK));
        assertEquals(ALLOW, budget.beginRound());
        assertEquals(OUT_OF_SEQUENCE, budget.tryStartCall(1, -1));
        assertEquals(ALLOW, budget.tryStartCall(1, 2));
        assertEquals(OUT_OF_SEQUENCE, budget.beginRound());
        assertEquals(OUT_OF_SEQUENCE, budget.tryStartCall(1, 2));
        assertEquals(OUT_OF_SEQUENCE, budget.tryStartCall(1, 1));
        assertEquals(new Snapshot(1, 1, 1, 1, 0), budget.snapshot());
        assertEquals(ALLOW, budget.beginModel(ASK));
        assertEquals(OUT_OF_SEQUENCE, budget.tryStartCall(1, 3));
        assertEquals(ALLOW, budget.beginRound());
        assertEquals(OUT_OF_SEQUENCE, budget.tryStartCall(1, 3));
        assertEquals(ALLOW, budget.tryStartCall(2, 0));
        assertEquals(new Snapshot(2, 2, 2, 1, 0), budget.snapshot());
    }

    @Test
    void reserveAndDeadlineAreRecheckedAtDispatch() {
        var clock = new AtomicLong(123);
        var limits = new Limits(5, 4, 9, 4, 100, 20);
        var first = new ExecutionBudget(limits, clock::get);
        var second = new ExecutionBudget(limits, clock::get);
        startRound(first);
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(79));
        assertEquals(ALLOW, first.tryStartCall(1, 0));
        assertEquals(ALLOW, second.checkModel(ASK));
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
        assertEquals(TIME_RESERVE, first.tryStartCall(1, 1));
        assertEquals(TIME_RESERVE, second.beginModel(ASK));
        assertEquals(ALLOW, first.beginModel(FINAL));
        assertEquals(ALLOW, second.checkModel(FINAL));
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(20));
        assertEquals(DEADLINE, second.beginModel(FINAL));
        assertEquals(DEADLINE, second.beginModel(ASK));
        assertEquals(new Snapshot(0, 0, 0, 0, 0), second.snapshot());
        assertEquals(new Snapshot(2, 1, 1, 1, 1), first.snapshot());
    }

    @Test
    void smallLimitCombinationsAlwaysLeaveOneFinalSlot() {
        for (int m = 1; m <= 6; m++)
            for (int r = 0; r <= 5; r++)
                for (int c = 0; c <= 10; c++)
                    for (int k = 1; k <= 4; k++) {
                        var budget = new ExecutionBudget(new Limits(m, r, c, k));
                        int rounds = 0;
                        while (budget.beginModel(ASK) == ALLOW) {
                            assertTrue(++rounds <= Math.min(r, m - 1));
                            assertEquals(ALLOW, budget.beginRound());
                            for (int i = 0; i < k + 2; i++) {
                                budget.tryStartCall(rounds, i);
                                var s = budget.snapshot();
                                assertTrue(s.callsUsed() <= c && s.callsThisRound() <= k);
                            }
                        }
                        assertEquals(Math.min(Math.min(r, m - 1), (c + k - 1) / k), rounds);
                        assertEquals(ALLOW, budget.beginModel(FINAL));
                        assertEquals(rounds + 1, budget.snapshot().modelUsed());
                        assertEquals(Math.min(c, rounds * k), budget.snapshot().callsUsed());
                    }
    }

    @Test
    void concurrentDuplicateAdmissionsAreAtomicAndChatsStayIsolated() throws Exception {
        var limits = Limits.defaults();
        var first = new ExecutionBudget(limits);
        var second = new ExecutionBudget(limits);
        startRound(first);
        assertOneWinner(() -> first.tryStartCall(1, 0));
        assertOneWinner(() -> first.beginModel(FINAL));
        assertEquals(new Snapshot(2, 1, 1, 1, 1), first.snapshot());
        assertEquals(new Snapshot(0, 0, 0, 0, 0), second.snapshot());
        startRound(second);
        assertEquals(ALLOW, second.tryStartCall(1, 0));
    }

    private static void assertOneWinner(Supplier<ExecutionBudget.Decision> attempt) throws Exception {
        try (var pool = Executors.newFixedThreadPool(8)) {
            var start = new CountDownLatch(1);
            var tasks = IntStream.range(0, 32).mapToObj(i -> pool.submit(() -> {
                start.await();
                return attempt.get();
            })).toList();
            start.countDown();
            int winners = 0;
            for (var task : tasks) {
                if (task.get(5, TimeUnit.SECONDS) == ALLOW) winners++;
            }
            assertEquals(1, winners);
        }
    }
}
