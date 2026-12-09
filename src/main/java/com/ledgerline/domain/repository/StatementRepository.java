package com.ledgerline.domain.repository;

import com.ledgerline.domain.model.PostingDirection;
import com.ledgerline.domain.model.StatementLine;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface StatementRepository {

    /**
     * Newest first, keyset-paginated on posting seq.
     *
     * @param accountIds     the account, or for a striped parent its stripes (ADR-014), merged by seq
     * @param beforeSeq      only postings with seq < beforeSeq; null for the newest page
     * @param currentBalance the account balance read in the same snapshot, used to derive balanceAfter
     */
    List<StatementLine> page(List<UUID> accountIds, PostingDirection normalBalance, long currentBalance, Long beforeSeq, int limit);

    /**
     * Settlement matching (ADR-016): for each journal entry whose idempotency reference is in {@code references}, its
     * net signed effect on {@code accountIds} (+ raises the balance). References with no entry on these accounts are absent.
     */
    Map<String, Long> netAmountsByReference(List<UUID> accountIds, PostingDirection normalBalance, Collection<String> references);
}
