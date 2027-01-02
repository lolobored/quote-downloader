package org.lolobored.quotedownloader.service.banktivity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.quotedownloader.model.Quote;
import org.lolobored.quotedownloader.model.banktivity.PendingPrice;
import org.lolobored.quotedownloader.model.banktivity.SyncSummary;
import org.lolobored.quotedownloader.model.config.Fund;
import org.lolobored.quotedownloader.model.config.Provider;

class PriceSyncServiceTest {

  private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
  private static final String SECURITIES =
      "[{\"symbol\":\"d05.si\",\"name\":\"dbs\",\"currency\":\"SGD\"},"
          + "{\"symbol\":\"rdfl\",\"name\":\"RLP DFL Growth\",\"currency\":\"GBP\"}]";
  private static final String OPEN =
      "exit code 1: Banktivity is currently open. Please close Banktivity before making changes";

  @TempDir Path dir;

  /** Answers import calls from a queue of outputs/failures, recording the CSV of each. */
  static class ScriptedRunner implements BanktivityCli.CommandRunner {
    final Deque<Object> answers = new ArrayDeque<>();
    final List<String> symbols = new ArrayList<>();
    final List<String> csvs = new ArrayList<>();
    final Map<String, TreeMap<LocalDate, String>> history = new HashMap<>();
    IOException readFailure;
    int listCalls;

    void stored(String symbol, LocalDate date, String closePrice) {
      history.computeIfAbsent(symbol, k -> new TreeMap<>()).put(date, closePrice);
    }

    @Override
    public String run(List<String> command, boolean readOnly) throws IOException {
      if (command.contains("list")) {
        listCalls++;
        return SECURITIES;
      }
      if (command.contains("prices")) {
        if (readFailure != null) {
          throw readFailure;
        }
        LocalDate end = LocalDate.parse(command.get(command.indexOf("--end-date") + 1));
        Map.Entry<LocalDate, String> latest =
            history
                .getOrDefault(command.get(command.indexOf("--symbol") + 1), new TreeMap<>())
                .floorEntry(end);
        return latest == null
            ? "[]"
            : "[{\"date\":\"%s\",\"closePrice\":%s}]".formatted(latest.getKey(), latest.getValue());
      }
      symbols.add(command.get(command.indexOf("--symbol") + 1));
      csvs.add(Files.readString(Path.of(command.get(command.indexOf("--file") + 1))));
      Object answer = answers.isEmpty() ? "{\"imported\":1,\"skipped\":0}" : answers.poll();
      if (answer instanceof IOException e) {
        throw e;
      }
      return (String) answer;
    }
  }

  private ScriptedRunner runner = new ScriptedRunner();
  private PendingPrices pending;

  private PriceSyncService service(String stdin) {
    pending = new PendingPrices(dir.resolve("pending-prices.json"));
    return new PriceSyncService(
        new BanktivityCli(runner, "cli", null),
        pending,
        new BufferedReader(new StringReader(stdin)));
  }

  private static Quote quote(String symbol, String price) {
    Quote q = new Quote("name", "id", new BigDecimal(price), "SGD", DAY);
    q.setBanktivitySymbol(symbol);
    return q;
  }

  private static Provider provider(String name, Fund... funds) {
    Provider p = new Provider();
    p.setName(name);
    p.setFunds(List.of(funds));
    return p;
  }

  private static Fund fund(String fundId, String symbol, String currency) {
    Fund f = new Fund();
    f.setFundId(fundId);
    f.setFundName(fundId);
    f.setBanktivitySymbol(symbol);
    f.setCurrency(currency);
    return f;
  }

  // --- validation ---

  @Test
  void unknownSymbolFailsValidationListingKnownSymbols() {
    Provider yahoo = provider("yahoo", fund("D05.SI", "d05.si", "SGD"), fund("X", "nope", "SGD"));

    assertThatThrownBy(() -> service("").validate(List.of(yahoo)))
        .isInstanceOf(BanktivityException.class)
        .hasMessageContaining("nope")
        .hasMessageContaining("d05.si")
        .hasMessageContaining("rdfl");
  }

  @Test
  void symbolMatchIsCaseInsensitive() {
    service("").validate(List.of(provider("yahoo", fund("D05.SI", "D05.SI", "SGD"))));
  }

  @Test
  void noSymbolsSkipsCli() {
    service("").validate(List.of(provider("yahoo", fund("D05.SI", null, "SGD"))));

    assertThat(runner.listCalls).isZero();
  }

  @Test
  void disabledProvidersAreNotValidated() {
    Provider off = provider("yahoo", fund("X", "nope", "SGD"));
    off.setEnabled(false);

    service("").validate(List.of(off));

    assertThat(runner.listCalls).isZero();
  }

  // --- linking ---

  @Test
  void linksQuoteToFundSymbol() {
    Provider rl = provider("royal london", fund("RLP Workplace Growth", "rdfl", "GBP"));
    Quote q = new Quote("RLP Workplace Growth", "RLP Workplace Growth", BigDecimal.ONE, "GBP", DAY);
    Quote other = new Quote("Other", "Other", BigDecimal.ONE, "GBP", DAY);

    PriceSyncService.linkSymbols(List.of(q, other), rl);

    assertThat(q.getBanktivitySymbol()).isEqualTo("rdfl");
    assertThat(other.getBanktivitySymbol()).isNull();
  }

  // --- sync ---

  @Test
  void importsOneCallPerSymbol() {
    runner.answers.add("{\"imported\":1,\"skipped\":0}");
    runner.answers.add("{\"imported\":0,\"skipped\":1}");

    SyncSummary summary =
        service("").sync(List.of(quote("d05.si", "62.17"), quote("rdfl", "0.933")));

    assertThat(runner.symbols).containsExactly("d05.si", "rdfl");
    assertThat(runner.csvs.get(1)).isEqualTo("date,close\n2026-12-30,0.933\n");
    assertThat(summary).isEqualTo(new SyncSummary(1, 0, 1, 0, 0));
  }

  @Test
  void countsPricesUpdatedSinceAnEarlierRun() {
    runner.answers.add("{\"imported\":0,\"updated\":1,\"skipped\":0}");
    runner.answers.add("{\"imported\":0,\"updated\":0,\"skipped\":1}");

    SyncSummary summary =
        service("").sync(List.of(quote("d05.si", "62.40"), quote("rdfl", "0.933")));

    assertThat(summary).isEqualTo(new SyncSummary(0, 1, 1, 0, 0));
    assertThat(pending.load()).isEmpty();
  }

  @Test
  void priceEqualToTheLatestEarlierOneIsNotWritten() {
    // as Banktivity stores 61.63
    runner.stored("d05.si", DAY.minusDays(3), "61.629999999999995");

    SyncSummary summary =
        service("").sync(List.of(quote("d05.si", "61.6300"), quote("rdfl", "0.933")));

    assertThat(runner.symbols).containsExactly("rdfl");
    assertThat(summary).isEqualTo(new SyncSummary(1, 0, 1, 0, 0));
    assertThat(pending.load()).isEmpty();
  }

  @Test
  void smallPriceChangeIsWritten() {
    runner.stored("rdfl", DAY.minusDays(1), "0.933");

    service("").sync(List.of(quote("rdfl", "0.9331")));

    assertThat(runner.csvs).containsExactly("date,close\n2026-12-30,0.9331\n");
  }

  @Test
  void priceBackToYesterdaysReplacesTheOneOfAnEarlierRun() {
    runner.stored("rdfl", DAY.minusDays(1), "0.933");
    runner.stored("rdfl", DAY, "0.940");

    service("").sync(List.of(quote("rdfl", "0.933")));

    assertThat(runner.csvs).containsExactly("date,close\n2026-12-30,0.933\n");
  }

  @Test
  void pendingPricesAreComparedWithTheOneBefore() {
    runner.stored("rdfl", DAY.minusDays(4), "0.920");
    PriceSyncService service = service("");
    pending.save(
        List.of(
            new PendingPrice("rdfl", DAY.minusDays(3), new BigDecimal("0.920")),
            new PendingPrice("rdfl", DAY.minusDays(2), new BigDecimal("0.924")),
            new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924"))));

    SyncSummary summary = service.sync(List.of(quote("rdfl", "0.920")));

    assertThat(runner.csvs).containsExactly("date,close\n2026-12-28,0.924\n2026-12-30,0.92\n");
    assertThat(summary.unchanged()).isEqualTo(2);
    assertThat(pending.load()).isEmpty();
  }

  @Test
  void unreadableHistoryStillImports() {
    runner.readFailure = new IOException("exit code 1: cannot read");

    SyncSummary summary = service("").sync(List.of(quote("rdfl", "0.933")));

    assertThat(runner.symbols).containsExactly("rdfl");
    assertThat(summary).isEqualTo(new SyncSummary(1, 0, 0, 0, 0));
  }

  @Test
  void mergesPendingFirstNewPriceWins() {
    PriceSyncService service = service("");
    pending.save(
        List.of(
            new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924")),
            new PendingPrice("rdfl", DAY, new BigDecimal("0.900"))));

    service.sync(List.of(quote("rdfl", "0.933"), quote("rdfl", "0.934")));

    assertThat(runner.csvs).containsExactly("date,close\n2026-12-29,0.924\n2026-12-30,0.934\n");
  }

  @Test
  void openVaultPromptsThenRetries() {
    runner.answers.add(new IOException(OPEN));

    SyncSummary summary = service("\n").sync(List.of(quote("rdfl", "0.933")));

    assertThat(runner.symbols).containsExactly("rdfl", "rdfl");
    assertThat(summary.imported()).isEqualTo(1);
    assertThat(pending.load()).isEmpty();
  }

  @Test
  void skipAnswerKeepsPricesPending() {
    runner.answers.add(new IOException(OPEN));

    SyncSummary summary =
        service("s\n").sync(List.of(quote("rdfl", "0.933"), quote("d05.si", "62.17")));

    // after skipping, the other symbol is not tried either
    assertThat(runner.symbols).containsExactly("rdfl");
    assertThat(summary.pending()).isEqualTo(2);
    assertThat(pending.load())
        .containsExactlyInAnyOrder(
            new PendingPrice("rdfl", DAY, new BigDecimal("0.933")),
            new PendingPrice("d05.si", DAY, new BigDecimal("62.17")));
  }

  @Test
  void endOfInputKeepsPricesPending() {
    runner.answers.add(new IOException(OPEN));

    SyncSummary summary = service("").sync(List.of(quote("rdfl", "0.933")));

    assertThat(summary.pending()).isEqualTo(1);
    assertThat(pending.load()).hasSize(1);
  }

  @Test
  void otherCliErrorKeepsPricesPending() {
    runner.answers.add(new IOException("exit code 1: Security not found: rdfl"));

    SyncSummary summary =
        service("").sync(List.of(quote("rdfl", "0.933"), quote("d05.si", "62.17")));

    assertThat(runner.symbols).containsExactly("rdfl", "d05.si");
    assertThat(summary).isEqualTo(new SyncSummary(1, 0, 0, 1, 0));
    assertThat(pending.load())
        .containsExactly(new PendingPrice("rdfl", DAY, new BigDecimal("0.933")));
  }

  @Test
  void successClearsPendingFile() {
    PriceSyncService service = service("");
    pending.save(List.of(new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924"))));

    service.sync(List.of());

    assertThat(runner.symbols).containsExactly("rdfl");
    assertThat(dir.resolve("pending-prices.json")).doesNotExist();
  }

  @Test
  void quotesWithoutSymbolCountAsNotLinked() {
    SyncSummary summary = service("").sync(List.of(quote(null, "1.0")));

    assertThat(runner.symbols).isEmpty();
    assertThat(summary).isEqualTo(new SyncSummary(0, 0, 0, 0, 1));
  }
}
