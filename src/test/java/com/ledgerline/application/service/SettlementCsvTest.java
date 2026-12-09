package com.ledgerline.application.service;

import com.ledgerline.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SettlementCsvTest {

    @Test
    @DisplayName("Header, BOM, CRLF, blank lines and spaces are tolerated; line numbers point at the file")
    void parsesTheSimpleFormat() {
        String csv = "﻿reference,amount_minor\r\n ord-1 , 500 \r\n\r\nord-2,-120\n";
        assertThat(SettlementCsv.parse(csv)).containsExactly(
                new SettlementCsv.Row(2, "ord-1", 500),
                new SettlementCsv.Row(4, "ord-2", -120));
    }

    @Test
    @DisplayName("No header is fine too")
    void headerIsOptional() {
        assertThat(SettlementCsv.parse("a,1")).containsExactly(new SettlementCsv.Row(1, "a", 1));
    }

    @Test
    @DisplayName("Any bad line rejects the whole file with its line number")
    void rejectsMalformedFiles() {
        assertThatThrownBy(() -> SettlementCsv.parse("ord-1,500\nord-2,5.00"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("line 2").hasMessageContaining("5.00");
        assertThatThrownBy(() -> SettlementCsv.parse("ord-1,500,USD"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("line 1: expected 2 columns");
        assertThatThrownBy(() -> SettlementCsv.parse("ord-1,500\nord-1,500"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("line 2: duplicate reference ord-1");
        assertThatThrownBy(() -> SettlementCsv.parse(" ,500"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("reference must be");
        assertThatThrownBy(() -> SettlementCsv.parse("reference,amount_minor\n\n"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("no lines");
        assertThatThrownBy(() -> SettlementCsv.parse(null)).isInstanceOf(InvalidRequestException.class);

        StringBuilder big = new StringBuilder();
        for (int i = 0; i <= SettlementCsv.MAX_LINES; i++) {
            big.append("r").append(i).append(",1\n");
        }
        assertThatThrownBy(() -> SettlementCsv.parse(big.toString()))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("more than " + SettlementCsv.MAX_LINES);
    }
}
