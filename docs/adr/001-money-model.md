# ADR 001 — The money model

**Status:** accepted (M1)
**Date:** 14 November 2026

## Context

Before this change, Ranger had one kind of record: a parsed receipt whose `total` always counted as
spending. Investments were a hack — a receipt whose *category* was `INVESTMENT` was skipped by the
analytics. That could not express four things a real ledger needs:

1. A refunded order kept inflating spending forever.
2. A credit-card bill payment or wallet top-up looked like spending.
3. "Investment" was a category, so a shopping record could never be both a purchase and a
   contribution, and the rules lived in two places (the parser and the analytics).
4. Nothing linked a refund to the purchase it reversed.

## Decision

Add a `kind` column, separate from `category`:

| kind | counts as spend | appears in |
|---|---|---|
| `SPEND` | yes | Camp, Trail, analytics |
| `REFUND` | subtracts | Camp, Trail, linked to its purchase |
| `TRANSFER` | no | listed only |
| `INVESTMENT` | no | the Stash |

Rules:

- **`totalSpend` is net:** `sum(SPEND) − sum(REFUND)`. The API also returns `grossSpend` and
  `refunded` so no screen has to guess how the net was reached.
- **A refund inherits the purchase's `occurred_at`.** That way it cancels the spend in the same
  month and the same late-night window, rather than landing in whichever period the money came back.
- **Refunds are capped.** The sum of refunds against a purchase may never exceed the purchase
  total. Omitting the amount refunds whatever remains.
- **Only a `SPEND` record can be refunded.** Investments and transfers cannot.
- **A refunded purchase cannot become a transfer**, because the refund would be orphaned.
- **Deleting a purchase deletes its refunds with it**, so spending cannot drift downwards forever.
- **Transfers are excluded from every total**, including late-night and junk-food, but remain
  visible in the ledger so the user can still see the movement.
- **Refunds carry no item lines.** They reduce the amount spent, not what was ordered — the junk-food
  total still reflects the food that was actually eaten.
- **Investments are manual in this milestone.** No Groww parser yet; `POST /api/private/investments`
  records a contribution, and it never touches spending totals.

## Consequences

- Existing rows are migrated to `SPEND`, except rows whose category was `INVESTMENT`.
- `receiptCount` counts records, not purchases. A refunded purchase therefore shows as two records.
  The UI must say "records" rather than "receipts" where that matters.
- The parser still produces `SPEND` for every parsed receipt. Detecting refund/cancellation emails is
  M2 work; this milestone makes the *model* correct so that work has somewhere to land.
- Net spend can be negative if data is inconsistent (a refund without its purchase). Nothing clamps
  it silently; the UI shows what the data says.

## Not in this milestone

- No UI for creating refunds, transfers or contributions (M1b).
- No live portfolio valuation and no units/NAV fields (M3).
- No automatic refund detection from Gmail (M2).
