package org.lolobored.quotedownloader.service.banktivity;

import java.io.BufferedReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.lolobored.quotedownloader.model.Quote;
import org.lolobored.quotedownloader.model.banktivity.ImportResult;
import org.lolobored.quotedownloader.model.banktivity.PendingPrice;
import org.lolobored.quotedownloader.model.banktivity.Security;
import org.lolobored.quotedownloader.model.banktivity.StoredPrice;
import org.lolobored.quotedownloader.model.banktivity.SyncSummary;
import org.lolobored.quotedownloader.model.config.Fund;
import org.lolobored.quotedownloader.model.config.Provider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Writes scraped prices into Banktivity's price history. */
public class PriceSyncService {

  private static final Logger logger = LoggerFactory.getLogger(PriceSyncService.class);

  static final String OPEN_PROMPT =
      "Banktivity is open — quit it and press Enter to sync prices, or type s to skip: ";

  /** Relative difference below which prices are equal: Banktivity stores them as binary floats. */
  private static final BigDecimal ROUNDING = new BigDecimal("1e-9");

  private final BanktivityCli cli;
  private final PendingPrices pending;
  private final BufferedReader stdin;

  public PriceSyncService(BanktivityCli cli, PendingPrices pending, BufferedReader stdin) {
    this.cli = cli;
    this.pending = pending;
    this.stdin = stdin;
  }

  /**
   * Checks every banktivitySymbol of the enabled providers against Banktivity's securities.
   *
   * @throws BanktivityException naming the unknown symbols and listing Banktivity's
   */
  public void validate(List<Provider> providers) {
    List<Fund> linked =
        providers.stream()
            .filter(Provider::isEnabled)
            .flatMap(p -> p.getFunds().stream())
            .filter(f -> hasSymbol(f.getBanktivitySymbol()))
            .toList();
    if (linked.isEmpty()) {
      return;
    }
    Map<String, Security> securities = new LinkedHashMap<>();
    for (Security s : cli.securities()) {
      securities.put(s.symbol().toLowerCase(), s);
    }
    List<String> unknown = new ArrayList<>();
    for (Fund fund : linked) {
      Security security = securities.get(fund.getBanktivitySymbol().toLowerCase());
      if (security == null) {
        unknown.add(fund.getBanktivitySymbol() + " (" + fund.getFundName() + ")");
      } else if (fund.getCurrency() != null
          && !fund.getCurrency().equalsIgnoreCase(security.currency())) {
        logger.warn(
            "Fund [{}] is in {} but Banktivity security [{}] is in {}",
            fund.getFundName(),
            fund.getCurrency(),
            security.symbol(),
            security.currency());
      }
    }
    if (!unknown.isEmpty()) {
      Set<String> known = new TreeSet<>();
      securities.values().forEach(s -> known.add(s.symbol()));
      throw new BanktivityException(
          "Unknown banktivitySymbol in the config: "
              + String.join(", ", unknown)
              + ". Banktivity securities: "
              + String.join(", ", known),
          null);
    }
  }

  /** Sets each quote's banktivitySymbol from the provider's fund with the same fundId. */
  public static void linkSymbols(List<Quote> quotes, Provider provider) {
    Map<String, String> symbols =
        provider.getFunds().stream()
            .filter(f -> f.getFundId() != null && hasSymbol(f.getBanktivitySymbol()))
            .collect(Collectors.toMap(Fund::getFundId, Fund::getBanktivitySymbol, (a, b) -> a));
    quotes.forEach(q -> q.setBanktivitySymbol(symbols.get(q.getTickerOrId())));
  }

  /**
   * Imports the pending prices and the quotes' prices, one CLI call per symbol, leaving out those
   * equal to the security's latest price at their date. When Banktivity is open, asks to quit it;
   * prices that can't be imported are saved to the pending file.
   */
  public SyncSummary sync(List<Quote> quotes) {
    // symbol → date → price; pending first so a newly scraped price for the same date wins
    Map<String, Map<LocalDate, BigDecimal>> bySymbol = new LinkedHashMap<>();
    for (PendingPrice p : pending.load()) {
      bySymbol.computeIfAbsent(p.symbol(), k -> new TreeMap<>()).put(p.date(), p.price());
    }
    int notLinked = 0;
    for (Quote q : quotes) {
      if (!hasSymbol(q.getBanktivitySymbol())) {
        notLinked++;
        continue;
      }
      bySymbol
          .computeIfAbsent(q.getBanktivitySymbol(), k -> new TreeMap<>())
          .put(q.getDate(), q.getPrice());
    }

    int imported = 0;
    int updated = 0;
    int unchanged = 0;
    boolean skipped = false;
    List<PendingPrice> stillPending = new ArrayList<>();
    for (Map.Entry<String, Map<LocalDate, BigDecimal>> entry : bySymbol.entrySet()) {
      String symbol = entry.getKey();
      Map<LocalDate, BigDecimal> prices = changedPrices(symbol, entry.getValue());
      int same = entry.getValue().size() - prices.size();
      unchanged += same;
      if (prices.isEmpty()) {
        logger.info("Banktivity [{}]: price unchanged, nothing to write", symbol);
        continue;
      }
      Attempt attempt = skipped ? Attempt.SKIPPED : importAskingToCloseBanktivity(symbol, prices);
      if (attempt.result() == null) {
        skipped = skipped || attempt.userSkipped();
        prices.forEach((date, price) -> stillPending.add(new PendingPrice(symbol, date, price)));
        continue;
      }
      imported += attempt.result().imported();
      updated += attempt.result().updated();
      unchanged += attempt.result().skipped();
      logger.info(
          "Banktivity [{}]: {} imported, {} updated, {} unchanged",
          symbol,
          attempt.result().imported(),
          attempt.result().updated(),
          same + attempt.result().skipped());
    }
    pending.save(stillPending);
    if (!stillPending.isEmpty()) {
      logger.warn(
          "{} prices not written to Banktivity — kept in [{}] for the next run",
          stillPending.size(),
          pending.file());
    }
    return new SyncSummary(imported, updated, unchanged, stillPending.size(), notLinked);
  }

  /**
   * The prices that differ from the one before them, in Banktivity or earlier in {@code prices}.
   * All of them when Banktivity's can't be read: a repeated price is better than a lost one.
   */
  private Map<LocalDate, BigDecimal> changedPrices(
      String symbol, Map<LocalDate, BigDecimal> prices) {
    Map<LocalDate, BigDecimal> changed = new TreeMap<>();
    StoredPrice previous = null;
    try {
      for (Map.Entry<LocalDate, BigDecimal> entry : new TreeMap<>(prices).entrySet()) {
        LocalDate date = entry.getKey();
        Optional<StoredPrice> stored = cli.latestPrice(symbol, date);
        // on the same date the price about to be written replaces Banktivity's
        if (stored.isPresent()
            && (previous == null || stored.get().date().isAfter(previous.date()))) {
          previous = stored.get();
        }
        if (previous == null || !samePrice(previous.price(), entry.getValue())) {
          changed.put(date, entry.getValue());
          previous = new StoredPrice(date, entry.getValue());
        }
      }
      return changed;
    } catch (RuntimeException e) {
      logger.warn(
          "Could not read the latest price of [{}], writing it even if unchanged: {}",
          symbol,
          e.getMessage());
      return prices;
    }
  }

  private static boolean samePrice(BigDecimal a, BigDecimal b) {
    return a.subtract(b).abs().compareTo(a.abs().max(b.abs()).multiply(ROUNDING)) <= 0;
  }

  /** An import's result, or null with whether the user chose to skip the sync. */
  private record Attempt(ImportResult result, boolean userSkipped) {
    static final Attempt SKIPPED = new Attempt(null, true);
    static final Attempt FAILED = new Attempt(null, false);
  }

  private Attempt importAskingToCloseBanktivity(String symbol, Map<LocalDate, BigDecimal> prices) {
    while (true) {
      try {
        return new Attempt(cli.importPrices(symbol, prices), false);
      } catch (BanktivityException e) {
        if (!BanktivityCli.isVaultOpen(e)) {
          logger.error("Could not import prices for [{}]: {}", symbol, e.getMessage());
          return Attempt.FAILED;
        }
        if (!userWantsToRetry()) {
          return Attempt.SKIPPED;
        }
      }
    }
  }

  private boolean userWantsToRetry() {
    System.out.println();
    System.out.print(">>> " + OPEN_PROMPT);
    System.out.flush();
    try {
      String answer = stdin.readLine();
      return answer != null && !answer.trim().equalsIgnoreCase("s");
    } catch (IOException e) {
      return false;
    }
  }

  private static boolean hasSymbol(String symbol) {
    return symbol != null && !symbol.isBlank();
  }
}
