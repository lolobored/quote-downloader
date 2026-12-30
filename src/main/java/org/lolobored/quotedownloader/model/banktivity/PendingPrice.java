package org.lolobored.quotedownloader.model.banktivity;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A price not yet imported into Banktivity. */
public record PendingPrice(String symbol, LocalDate date, BigDecimal price) {}
