package com.ranger.backend.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** API contracts deliberately contain no JPA entities or raw email bodies. */
public final class Models {
    private Models() {}
    public record Item(UUID id, String name, BigDecimal amount, boolean junkFood) {}
    public record Fee(String label, BigDecimal amount) {}
    public record Receipt(UUID id, String merchant, String category, Instant occurredAt,
                          boolean approximateTime, BigDecimal total, BigDecimal fees,
                          List<Item> items, List<Fee> feeDetails, String source, boolean reviewRequired,
                          String kind, UUID relatedReceiptId) {}
    /**
     * totalSpend is net: spending minus refunds.
     * grossSpend and refunded are exposed so the UI never has to guess how the net was reached.
     */
    public record Summary(BigDecimal totalSpend, BigDecimal extraFees, BigDecimal lateNight,
                          BigDecimal junkFood, int junkItemsWithoutPrice, BigDecimal investments,
                          int receiptCount, String timezone, String lateStart, String lateEnd,
                          BigDecimal grossSpend, BigDecimal refunded, BigDecimal transfers) {}
    public record Snapshot(boolean demo, Summary summary, List<Receipt> receipts) {}
    public record ImportRequest(@NotBlank @Size(max=100000) String html, @NotNull Instant receivedAt) {}
    public record ItemUpdate(boolean junkFood) {}
    public record GmailRequest(@NotBlank @Size(max=4096) String accessToken) {}
    public record GmailResult(int scanned, int imported, int duplicates, int skipped, String message) {}
    /** amount is optional: omitting it refunds whatever is still unrefunded on the receipt. */
    public record RefundRequest(@DecimalMin(value="0.01") @Digits(integer=10, fraction=2) BigDecimal amount) {}
    public record KindRequest(@NotBlank @Size(max=16) String kind) {}
    public record InvestmentRequest(@NotBlank @Size(max=120) String name,
                                    @NotNull @DecimalMin(value="0.01") @Digits(integer=10, fraction=2) BigDecimal amount,
                                    @NotNull Instant occurredAt) {}
}
