package org.lolobored.quotedownloader.model.banktivity;

/**
 * Outcome of a Banktivity sync, in prices: imported, updated because Banktivity had another price
 * for their date, unchanged since the latest price in Banktivity, left in the pending file, and
 * scraped for funds without a banktivitySymbol.
 */
public record SyncSummary(int imported, int updated, int unchanged, int pending, int notLinked) {}
