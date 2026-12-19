package com.ranger.backend.service;

import com.ranger.backend.api.Models.*;
import com.ranger.backend.domain.*;
import com.ranger.backend.parser.ReceiptParser;
import com.ranger.backend.parser.ReceiptParser.ParsedReceipt;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LedgerService {
    private final ReceiptRepository repo; private final ReceiptParser parser; private final AnalyticsService analytics;
    public LedgerService(ReceiptRepository repo, ReceiptParser parser, AnalyticsService analytics){this.repo=repo;this.parser=parser;this.analytics=analytics;}
    private static final List<String> DEMO = List.of("01-burger.html","02-pizza.html","03-groceries.html","04-books.html","05-snacks.html","06-investment.html","07-coffee.html");
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    public Snapshot demo(String zone,String start,String end) {
        List<Receipt> rows=DEMO.stream().map(name -> {
            try {
                String raw=new String(new ClassPathResource("demo/"+name).getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                ParsedReceipt parsed=parser.parse(raw, Instant.parse("2026-10-25T12:00:00Z"));
                return toDto(entity(parsed,"synthetic-demo","demo:"+name,"SAMPLE"));
            } catch (java.io.IOException e) { throw new IllegalStateException("Demo fixture is unavailable."); }
        }).toList();
        return new Snapshot(true, analytics.summarize(rows,zone,start,end),rows);
    }
    @Transactional(readOnly=true)
    public Snapshot userLedger(String uid,String zone,String start,String end) {
        List<Receipt> rows=repo.findByOwnerUidOrderByOccurredAtDesc(uid).stream().map(this::toDto).toList();
        return new Snapshot(false,analytics.summarize(rows,zone,start,end),rows);
    }
    @Transactional
    public boolean importHtml(String uid,String html,Instant received,String sourceKey,String source) {
        if (repo.existsByOwnerUidAndSourceKey(uid,sourceKey)) return false;
        ParsedReceipt parsed=parser.parse(html,received);
        repo.saveAndFlush(entity(parsed,uid,sourceKey,source));
        return true;
    }
    public static String manualKey(String html) {
        try { return "manual:"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(html.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
    @Transactional
    public void updateItem(String uid,UUID receiptId,UUID itemId,boolean junk) {
        LedgerReceipt receipt=repo.findByIdAndOwnerUid(receiptId,uid).orElseThrow(() -> new IllegalArgumentException("Receipt not found."));
        LedgerItem item=receipt.getItems().stream().filter(it -> it.getId().equals(itemId)).findFirst().orElseThrow(() -> new IllegalArgumentException("Item not found."));
        item.setJunkFood(junk);
    }
    @Transactional
    public void deleteOne(String uid,UUID id) {
        LedgerReceipt receipt=repo.findByIdAndOwnerUid(id,uid).orElseThrow(() -> new IllegalArgumentException("Receipt not found."));
        // Removing a purchase also removes the refunds recorded against it, so totals cannot drift.
        repo.findByOwnerUidAndRelatedReceiptId(uid,id).forEach(repo::delete);
        repo.delete(receipt);
    }
    @Transactional
    public void deleteAll(String uid) { repo.deleteByOwnerUid(uid); }
    public boolean exists(String uid,String key){return repo.existsByOwnerUidAndSourceKey(uid,key);}

    /** Money put toward an investment. It is never counted as spending. */
    @Transactional
    public Receipt addInvestment(String uid,String name,BigDecimal amount,Instant occurredAt) {
        String clean=name == null ? "" : name.replaceAll("[\\p{Cntrl}]"," ").replaceAll("\\s+"," ").trim();
        if (clean.isEmpty()) throw new IllegalArgumentException("Give the contribution a name.");
        if (amount == null || amount.signum() <= 0) throw new IllegalArgumentException("Contribution must be greater than zero.");
        if (occurredAt == null) throw new IllegalArgumentException("Contribution needs a date.");
        UUID id=UUID.randomUUID();
        LedgerReceipt r=new LedgerReceipt(id,uid,"investment:"+id,truncate(clean,120),"INVESTMENT",occurredAt,false,
                amount.setScale(2,RoundingMode.HALF_UP),ZERO,"MANUAL",false,ReceiptKind.INVESTMENT,null);
        repo.saveAndFlush(r);
        return toDto(r);
    }

    /**
     * Records money returned against a purchase. The refund inherits the purchase time so it
     * cancels the spend in the same period and the same late-night window.
     * Omitting the amount refunds whatever is still unrefunded.
     */
    @Transactional
    public Receipt markRefund(String uid,UUID receiptId,BigDecimal amount) {
        LedgerReceipt original=repo.findByIdAndOwnerUid(receiptId,uid).orElseThrow(() -> new IllegalArgumentException("Receipt not found."));
        if (original.getKind() != ReceiptKind.SPEND) throw new IllegalArgumentException("Only recorded spending can be refunded.");
        BigDecimal already=repo.findByOwnerUidAndRelatedReceiptId(uid,receiptId).stream()
                .map(LedgerReceipt::getTotal).reduce(ZERO,BigDecimal::add);
        if (already.compareTo(original.getTotal()) >= 0)
            throw new IllegalArgumentException("Nothing is left to refund on this receipt.");
        BigDecimal value=amount == null ? original.getTotal().subtract(already) : amount.setScale(2,RoundingMode.HALF_UP);
        if (value.signum() <= 0) throw new IllegalArgumentException("Nothing is left to refund on this receipt.");
        if (already.add(value).compareTo(original.getTotal()) > 0)
            throw new IllegalArgumentException("A refund cannot exceed the original amount.");
        UUID id=UUID.randomUUID();
        LedgerReceipt refund=new LedgerReceipt(id,uid,"refund:"+id,original.getMerchant(),original.getCategory(),
                original.getOccurredAt(),original.isApproximateTime(),value,ZERO,"MANUAL",false,ReceiptKind.REFUND,receiptId);
        repo.saveAndFlush(refund);
        return toDto(refund);
    }

    /** Reclassifies a purchase as a transfer between the user's own accounts, or back again. */
    @Transactional
    public Receipt setKind(String uid,UUID receiptId,String kindValue) {
        ReceiptKind kind;
        try { kind=ReceiptKind.valueOf(kindValue == null ? "" : kindValue.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Unknown record type."); }
        if (kind != ReceiptKind.SPEND && kind != ReceiptKind.TRANSFER)
            throw new IllegalArgumentException("Only spending and transfers can be changed here.");
        LedgerReceipt r=repo.findByIdAndOwnerUid(receiptId,uid).orElseThrow(() -> new IllegalArgumentException("Receipt not found."));
        if (r.getKind() != ReceiptKind.SPEND && r.getKind() != ReceiptKind.TRANSFER)
            throw new IllegalArgumentException("This record type cannot be changed.");
        if (kind == ReceiptKind.TRANSFER && !repo.findByOwnerUidAndRelatedReceiptId(uid,receiptId).isEmpty())
            throw new IllegalArgumentException("A refunded purchase cannot become a transfer.");
        r.setKind(kind);
        return toDto(r);
    }

    private static String truncate(String value,int max){return value.length() <= max ? value : value.substring(0,max);}

    private LedgerReceipt entity(ParsedReceipt p,String uid,String key,String source) {
        UUID id=UUID.nameUUIDFromBytes((uid+":"+key).getBytes(StandardCharsets.UTF_8));
        ReceiptKind kind="INVESTMENT".equals(p.category()) ? ReceiptKind.INVESTMENT : ReceiptKind.SPEND;
        LedgerReceipt r=new LedgerReceipt(id,uid,key,p.merchant(),p.category(),p.occurredAt(),p.approximateTime(),p.total(),p.fees(),source,p.reviewRequired() || "GMAIL".equals(source),kind,null);
        for (int i=0;i<p.items().size();i++){var item=p.items().get(i); r.addItem(new LedgerItem(UUID.nameUUIDFromBytes((id+":item:"+i).getBytes(StandardCharsets.UTF_8)),item.name(),item.amount(),item.junkFood()));}
        for (int i=0;i<p.feeDetails().size();i++){var fee=p.feeDetails().get(i); r.addFee(new LedgerFee(UUID.nameUUIDFromBytes((id+":fee:"+i).getBytes(StandardCharsets.UTF_8)),fee.label(),fee.amount()));}
        return r;
    }
    private Receipt toDto(LedgerReceipt r) {
        return new Receipt(r.getId(),r.getMerchant(),r.getCategory(),r.getOccurredAt(),r.isApproximateTime(),r.getTotal(),r.getFees(),
                r.getItems().stream().map(i -> new Item(i.getId(),i.getName(),i.getAmount(),i.isJunkFood())).toList(),
                r.getFeeDetails().stream().map(f -> new Fee(f.getLabel(),f.getAmount())).toList(),r.getSource(),r.isReviewRequired(),
                r.getKind().name(),r.getRelatedReceiptId());
    }
}
