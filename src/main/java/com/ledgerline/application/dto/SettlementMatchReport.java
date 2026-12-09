package com.ledgerline.application.dto;

import java.util.List;
import java.util.UUID;

/**
 * Result of matching one settlement file against an account (ADR-016). Every file line gets exactly one status.
 * {@code ledgerAmountMinor} is the entry's net effect on the account (+ raises its balance), null when unmatched.
 */
public record SettlementMatchReport(UUID accountId, int matched, int unmatched, int amountMismatch, List<Line> lines) {

    public enum Status { MATCHED, UNMATCHED, AMOUNT_MISMATCH }

    public record Line(int line, String reference, long fileAmountMinor, Long ledgerAmountMinor, Status status) {
    }

    public static SettlementMatchReport of(UUID accountId, List<Line> lines) {
        return new SettlementMatchReport(accountId, count(lines, Status.MATCHED), count(lines, Status.UNMATCHED),
                count(lines, Status.AMOUNT_MISMATCH), lines);
    }

    private static int count(List<Line> lines, Status status) {
        return (int) lines.stream().filter(l -> l.status() == status).count();
    }
}
