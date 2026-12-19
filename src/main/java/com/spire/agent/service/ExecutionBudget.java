package com.spire.agent.service;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * One instance per chat. Only Limits may be shared across chats.
 * Each admission is atomic, but the caller still dispatches a batch in order.
 * Charge immediately before dispatch, never on completion or replay.
 */
final class ExecutionBudget {
    enum Phase { ASK, FINAL }

    enum Decision {
        ALLOW, FINAL_ALREADY_STARTED, DEADLINE, TIME_RESERVE, FINAL_SLOT,
        ROUND_CAP, TOTAL_CALL_CAP, PER_ROUND_CAP, OUT_OF_SEQUENCE
    }

    /** A zero timeout disables time checks. One model slot is always reserved. */
    //预算配置 定义允许消耗多少资源
    record Limits(int maxModelRequests, int maxToolRounds, int maxToolCalls,
                  int maxCallsPerRound, long timeoutMs, long finalReserveMs) {
        Limits {
            if (maxModelRequests < 1 || maxToolRounds < 0 || maxToolCalls < 0 || maxCallsPerRound < 1) {
                throw new IllegalArgumentException("Require M >= 1, R >= 0, C >= 0, K >= 1");
            }
            if (timeoutMs < 0 || finalReserveMs < 0 || finalReserveMs > timeoutMs) {
                throw new IllegalArgumentException("Require 0 <= finalReserveMs <= timeoutMs");
            }
        }

        Limits(int maxModelRequests, int maxToolRounds, int maxToolCalls, int maxCallsPerRound) {
            this(maxModelRequests, maxToolRounds, maxToolCalls, maxCallsPerRound, 0, 0);
        }

        static Limits defaults() {
            return new Limits(5, 4, 9, 4);
        }
    }

    //运行快照，记录已经消耗的资源
    record Snapshot(int modelUsed, int roundsUsed, int callsUsed, int callsThisRound, int finalAttempts) {}

    private final Limits limits;
    private final LongSupplier nanoTime;
    private final long startedAt;
    private int modelUsed;
    private int roundsUsed;
    private int callsUsed;
    private int callsThisRound;
    private int lastOrdinal = -1;
    private boolean finalStarted;

    ExecutionBudget(Limits limits) {
        this(limits, System::nanoTime);
    }

    ExecutionBudget(Limits limits, LongSupplier nanoTime) {
        this.limits = Objects.requireNonNull(limits);
        this.nanoTime = Objects.requireNonNull(nanoTime);
        this.startedAt = nanoTime.getAsLong();
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(modelUsed, roundsUsed, callsUsed, callsThisRound, finalStarted ? 1 : 0);
    }

    /** Read-only preview. beginModel always checks again before charging. */
    synchronized Decision checkModel(Phase phase) {
        Objects.requireNonNull(phase);
        if (finalStarted) return Decision.FINAL_ALREADY_STARTED;
        Decision time = checkTime(phase == Phase.FINAL);
        if (time != Decision.ALLOW) return time;
        // Before FINAL, only ASK can have consumed slots and ASK cannot consume the last one.
        if (phase == Phase.FINAL) return Decision.ALLOW;
        if (roundsUsed >= limits.maxToolRounds()) return Decision.ROUND_CAP;
        if (callsUsed >= limits.maxToolCalls()) return Decision.TOTAL_CALL_CAP;
        if (modelUsed >= limits.maxModelRequests() - 1) return Decision.FINAL_SLOT;
        // An ASK must produce a batch before another ASK. A direct answer simply ends the chat.
        if (modelUsed != roundsUsed) return Decision.OUT_OF_SEQUENCE;
        return Decision.ALLOW;
    }

    synchronized Decision beginModel(Phase phase) {
        Decision decision = checkModel(phase);
        if (decision == Decision.ALLOW) {
            modelUsed++;
            finalStarted = phase == Phase.FINAL;
        }
        return decision;
    }

    /** Only for a validated batch from the current ASK, including an all-reused batch. */
    synchronized Decision beginRound() {
        if (finalStarted) return Decision.FINAL_ALREADY_STARTED;
        if (roundsUsed >= limits.maxToolRounds()) return Decision.ROUND_CAP;
        if (modelUsed == roundsUsed) return Decision.OUT_OF_SEQUENCE;
        roundsUsed++;
        callsThisRound = 0;
        lastOrdinal = -1;
        return Decision.ALLOW;
    }

    /**
     * One-based round and zero-based position in the original assistant batch.
     * Skip this method for cache hits and policy skips, so gaps in ordinals are valid.
     * Only ALLOW authorizes a single registry invocation, even if that invocation fails.
     */
    synchronized Decision tryStartCall(int round, int ordinal) {
        if (finalStarted) return Decision.FINAL_ALREADY_STARTED;
        if (roundsUsed == 0 || round != roundsUsed || modelUsed != roundsUsed || ordinal <= lastOrdinal) {
            return Decision.OUT_OF_SEQUENCE;
        }
        Decision time = checkTime(false);
        if (time != Decision.ALLOW) return time;
        if (callsUsed >= limits.maxToolCalls()) return Decision.TOTAL_CALL_CAP;
        if (callsThisRound >= limits.maxCallsPerRound()) return Decision.PER_ROUND_CAP;
        lastOrdinal = ordinal;
        callsThisRound++;
        callsUsed++;
        return Decision.ALLOW;
    }

    private Decision checkTime(boolean synthesis) {
        if (limits.timeoutMs() == 0) return Decision.ALLOW;
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(nanoTime.getAsLong() - startedAt);
        long remainingMs = limits.timeoutMs() - elapsedMs;
        if (remainingMs <= 0) return Decision.DEADLINE;
        if (!synthesis && remainingMs <= limits.finalReserveMs()) return Decision.TIME_RESERVE;
        return Decision.ALLOW;
    }
}
