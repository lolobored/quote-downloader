package org.lolobored.quotedownloader.model.banktivity;

/**
 * Outcome of a Banktivity sync, in prices: imported, already in Banktivity for their date, left in
 * the pending file, and scraped for funds without a banktivitySymbol.
 */
public record SyncSummary(int imported, int alreadyThere, int pending, int notLinked) {}
