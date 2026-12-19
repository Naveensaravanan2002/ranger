package com.ranger.backend.service;

import com.ranger.backend.api.Models.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.DateTimeException;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Money model: only SPEND adds to spending, REFUND subtracts from it, TRANSFER is excluded
 * entirely, and INVESTMENT is reported separately for the Stash.
 */
@Service
public class AnalyticsService {
    public Summary summarize(List<Receipt> receipts, String timezone, String startValue, String endValue) {
        ZoneId zone; LocalTime start, end;
        try { zone=ZoneId.of(timezone); start=LocalTime.parse(startValue); end=LocalTime.parse(endValue); }
        catch (DateTimeException ex) { throw new IllegalArgumentException("Invalid timezone or late-night interval."); }
        if (start.equals(end)) throw new IllegalArgumentException("Late-night start and end must be different.");

        BigDecimal gross=zero(), refunded=zero(), lateGross=zero(), lateRefunded=zero(),
                   fees=zero(), junk=zero(), investments=zero(), transfers=zero();
        int unknown=0;
        for (Receipt receipt : receipts) {
            String kind = receipt.kind() == null ? "SPEND" : receipt.kind();
            boolean late = inWindow(receipt.occurredAt(), zone, start, end);
            switch (kind) {
                case "INVESTMENT" -> investments = investments.add(receipt.total());
                case "TRANSFER" -> transfers = transfers.add(receipt.total());
                case "REFUND" -> {
                    refunded = refunded.add(receipt.total());
                    if (late) lateRefunded = lateRefunded.add(receipt.total());
                }
                default -> {
                    gross = gross.add(receipt.total());
                    fees = fees.add(receipt.fees());
                    if (late) lateGross = lateGross.add(receipt.total());
                    for (Item item : receipt.items()) if (item.junkFood()) {
                        if (item.amount() == null) unknown++; else junk = junk.add(item.amount());
                    }
                }
            }
        }
        return new Summary(gross.subtract(refunded), fees, lateGross.subtract(lateRefunded), junk, unknown,
                investments, receipts.size(), timezone, startValue, endValue, gross, refunded, transfers);
    }

    private static boolean inWindow(Instant at, ZoneId zone, LocalTime start, LocalTime end) {
        LocalTime time = at.atZone(zone).toLocalTime();
        return start.isBefore(end) ? !time.isBefore(start) && time.isBefore(end)
                : !time.isBefore(start) || time.isBefore(end);
    }
    private static BigDecimal zero(){return new BigDecimal("0.00");}
}
