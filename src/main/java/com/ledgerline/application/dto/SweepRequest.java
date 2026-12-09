package com.ledgerline.application.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.util.UUID;

/**
 * Move {@code amountMinor} out of a striped account (ADR-016) into a plain account. The striped account is the path
 * parameter; the idempotency key travels in the {@code Idempotency-Key} header, as for transfers.
 */
public record SweepRequest(
        @NotBlank(message = "Description is required")
        String description,

        @NotNull(message = "toAccountId is required")
        UUID toAccountId,

        @Positive(message = "amountMinor must be positive")
        long amountMinor
) {}
