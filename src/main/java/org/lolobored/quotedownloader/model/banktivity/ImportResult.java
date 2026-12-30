package org.lolobored.quotedownloader.model.banktivity;

/**
 * Outcome of one price import: {@code skipped} prices were already in Banktivity for their date.
 */
public record ImportResult(int imported, int skipped) {}
