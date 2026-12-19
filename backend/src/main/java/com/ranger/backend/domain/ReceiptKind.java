package com.ranger.backend.domain;

/**
 * What a record actually represents in the ledger.
 *
 * SPEND      money that left the account and counts as spending
 * REFUND     money returned; reduces spending, never adds to it
 * TRANSFER   movement between the user's own accounts; never spending
 * INVESTMENT money put toward an investment; shown in the Stash, never spending
 *
 * The {@code category} column is a separate axis (food, groceries, shopping...).
 */
public enum ReceiptKind {
    SPEND, REFUND, TRANSFER, INVESTMENT
}
