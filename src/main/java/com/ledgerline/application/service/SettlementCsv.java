package com.ledgerline.application.service;

import com.ledgerline.domain.exception.InvalidRequestException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The one settlement format v0.1 accepts (ADR-016): {@code reference,amount_minor} per line, an optional header line
 * starting with {@code reference}, blank lines ignored. {@code reference} is the Idempotency-Key the transfer was sent
 * with; {@code amount_minor} is the signed effect on the account (+ raises its balance).
 *
 * <p>Any malformed line rejects the whole file (400, with the line number): a half-read settlement file is worse than
 * none. A duplicate reference is rejected too, since two lines could otherwise both "match" one entry.
 */
// ponytail: no quoted fields, so a reference cannot contain a comma; switch to a CSV library when a real
// settlement provider's format needs quoting or more columns.
final class SettlementCsv {

    static final int MAX_LINES = 5_000;
    private static final int MAX_REFERENCE = 128; // same limit as the Idempotency-Key header

    record Row(int line, String reference, long amountMinor) {
    }

    private SettlementCsv() {
    }

    static List<Row> parse(String csv) {
        String text = csv == null ? "" : csv.startsWith("﻿") ? csv.substring(1) : csv;
        String[] lines = text.split("\\R");
        List<Row> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean first = true;
        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String line = lines[i].strip();
            if (line.isEmpty()) {
                continue;
            }
            String[] fields = line.split(",", -1);
            if (fields.length != 2) {
                throw bad(lineNo, "expected 2 columns: reference,amount_minor");
            }
            String reference = fields[0].strip();
            String amount = fields[1].strip();
            if (first && reference.equalsIgnoreCase("reference")) {
                first = false;
                continue;
            }
            first = false;
            if (reference.isEmpty() || reference.length() > MAX_REFERENCE) {
                throw bad(lineNo, "reference must be 1 to " + MAX_REFERENCE + " characters");
            }
            if (!seen.add(reference)) {
                throw bad(lineNo, "duplicate reference " + reference);
            }
            try {
                rows.add(new Row(lineNo, reference, Long.parseLong(amount)));
            } catch (NumberFormatException e) {
                throw bad(lineNo, "amount_minor must be a whole number of minor units, got '" + amount + "'");
            }
            if (rows.size() > MAX_LINES) {
                throw new InvalidRequestException("Settlement file has more than " + MAX_LINES + " lines; split it");
            }
        }
        if (rows.isEmpty()) {
            throw new InvalidRequestException("Settlement file has no lines to match");
        }
        return rows;
    }

    private static InvalidRequestException bad(int line, String why) {
        return new InvalidRequestException("Settlement file line " + line + ": " + why);
    }
}
