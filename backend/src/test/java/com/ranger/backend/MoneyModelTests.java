package com.ranger.backend;

import com.ranger.backend.api.Models.*;
import com.ranger.backend.service.LedgerService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Money-model rules against an in-memory database with fictional data.
 * Not a Gmail, Neon or real-merchant test.
 */
@SpringBootTest
class MoneyModelTests {
    @Autowired LedgerService ledger;

    /** The fictional Swiggy-shaped sample: total 285.00, fees 25.00, junk items 260.00. */
    private static final Instant ORDER_TIME = Instant.parse("2026-10-31T17:55:00Z"); // 23:25 Asia/Kolkata

    private String swiggy() throws Exception {
        try (var in = getClass().getResourceAsStream("/merchant-samples/swiggy-like.html")) {
            assertNotNull(in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    private static String uid() { return "money-" + UUID.randomUUID(); }
    private Receipt importSpend(String owner) throws Exception {
        assertTrue(ledger.importHtml(owner, swiggy(), ORDER_TIME, "gmail:test:" + UUID.randomUUID(), "GMAIL"));
        return ledger.userLedger(owner, "Asia/Kolkata", "23:00", "04:00").receipts().getFirst();
    }
    private Summary summary(String owner) {
        return ledger.userLedger(owner, "Asia/Kolkata", "23:00", "04:00").summary();
    }

    @Test void parsedReceiptsAreSpendingByDefault() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        Summary s = summary(owner);
        assertEquals("SPEND", purchase.kind());
        assertEquals(null, purchase.relatedReceiptId());
        assertEquals(new BigDecimal("285.00"), s.totalSpend());
        assertEquals(new BigDecimal("285.00"), s.grossSpend());
        assertEquals(new BigDecimal("0.00"), s.refunded());
    }

    @Test void refundReducesSpendByExactlyItsAmount() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        ledger.markRefund(owner, purchase.id(), new BigDecimal("85.00"));
        Summary s = summary(owner);
        assertEquals(new BigDecimal("285.00"), s.grossSpend());
        assertEquals(new BigDecimal("85.00"), s.refunded());
        assertEquals(new BigDecimal("200.00"), s.totalSpend());
        assertEquals(new BigDecimal("260.00"), s.junkFood(), "a refund must not rewrite what was ordered");
    }

    @Test void partialRefundsAccumulateUntilThePurchaseIsFullyRefunded() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        ledger.markRefund(owner, purchase.id(), new BigDecimal("100.00"));
        ledger.markRefund(owner, purchase.id(), new BigDecimal("185.00"));
        Summary s = summary(owner);
        assertEquals(new BigDecimal("285.00"), s.refunded());
        assertEquals(new BigDecimal("0.00"), s.totalSpend());
        var rejected = assertThrows(IllegalArgumentException.class,
                () -> ledger.markRefund(owner, purchase.id(), new BigDecimal("1.00")));
        assertTrue(rejected.getMessage().contains("Nothing is left"));
    }

    @Test void aRefundCannotExceedThePurchase() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        var rejected = assertThrows(IllegalArgumentException.class,
                () -> ledger.markRefund(owner, purchase.id(), new BigDecimal("300.00")));
        assertTrue(rejected.getMessage().contains("cannot exceed"));
        assertEquals(new BigDecimal("285.00"), summary(owner).totalSpend());
    }

    @Test void omittingTheAmountRefundsWhateverRemains() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        ledger.markRefund(owner, purchase.id(), new BigDecimal("85.00"));
        Receipt rest = ledger.markRefund(owner, purchase.id(), null);
        assertEquals(new BigDecimal("200.00"), rest.total());
        assertEquals(new BigDecimal("0.00"), summary(owner).totalSpend());
    }

    @Test void aRefundCancelsLateNightSpendingInTheSameWindow() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        assertEquals(new BigDecimal("285.00"), summary(owner).lateNight(), "23:25 is inside 23:00-04:00");
        ledger.markRefund(owner, purchase.id(), null);
        assertEquals(new BigDecimal("0.00"), summary(owner).lateNight());
        assertEquals(purchase.occurredAt(), ledger.userLedger(owner, "Asia/Kolkata", "23:00", "04:00")
                .receipts().stream().filter(r -> "REFUND".equals(r.kind())).findFirst().orElseThrow().occurredAt());
    }

    @Test void aTransferIsExcludedFromSpendingButStaysInTheLedger() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        Receipt moved = ledger.setKind(owner, purchase.id(), "TRANSFER");
        assertEquals("TRANSFER", moved.kind());
        Summary s = summary(owner);
        assertEquals(new BigDecimal("0.00"), s.totalSpend());
        assertEquals(new BigDecimal("0.00"), s.grossSpend());
        assertEquals(new BigDecimal("285.00"), s.transfers());
        assertEquals(1, s.receiptCount(), "it is still a record the user can see");
        assertEquals(new BigDecimal("0.00"), s.lateNight(), "a transfer is not late-night spending");
        assertEquals("SPEND", ledger.setKind(owner, purchase.id(), "spend").kind(), "and it can be undone");
    }

    @Test void aRefundedPurchaseCannotBecomeATransfer() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        ledger.markRefund(owner, purchase.id(), new BigDecimal("85.00"));
        assertThrows(IllegalArgumentException.class, () -> ledger.setKind(owner, purchase.id(), "TRANSFER"));
    }

    @Test void investmentContributionsNeverCountAsSpending() throws Exception {
        String owner = uid();
        Receipt contribution = ledger.addInvestment(owner, "Nifty 50 Index Fund", new BigDecimal("5000.00"), ORDER_TIME);
        assertEquals("INVESTMENT", contribution.kind());
        assertEquals("INVESTMENT", contribution.category());
        Summary s = summary(owner);
        assertEquals(new BigDecimal("0.00"), s.totalSpend());
        assertEquals(new BigDecimal("0.00"), s.lateNight());
        assertEquals(new BigDecimal("5000.00"), s.investments());
    }

    @Test void spendingAndInvestmentsCoexistWithoutMixing() throws Exception {
        String owner = uid();
        importSpend(owner);
        ledger.addInvestment(owner, "Index fund", new BigDecimal("5000.00"), ORDER_TIME);
        Summary s = summary(owner);
        assertEquals(new BigDecimal("285.00"), s.totalSpend(), "only the purchase is spending");
        assertEquals(new BigDecimal("5000.00"), s.investments(), "only the contribution is investing");
    }

    @Test void deletingAPurchaseAlsoRemovesTheRefundsRecordedAgainstIt() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        ledger.markRefund(owner, purchase.id(), new BigDecimal("85.00"));
        assertEquals(2, summary(owner).receiptCount());
        ledger.deleteOne(owner, purchase.id());
        Snapshot after = ledger.userLedger(owner, "Asia/Kolkata", "23:00", "04:00");
        assertEquals(0, after.receipts().size(), "an orphan refund would otherwise reduce spending forever");
        assertEquals(new BigDecimal("0.00"), after.summary().totalSpend());
        assertEquals(new BigDecimal("0.00"), after.summary().refunded());
    }

    @Test void unknownRecordTypesAreRejected() throws Exception {
        String owner = uid();
        Receipt purchase = importSpend(owner);
        assertThrows(IllegalArgumentException.class, () -> ledger.setKind(owner, purchase.id(), "FREEBIE"));
        assertThrows(IllegalArgumentException.class, () -> ledger.setKind(owner, purchase.id(), "REFUND"));
    }
}
