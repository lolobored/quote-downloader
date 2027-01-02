package org.lolobored.quotedownloader.service.banktivity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.quotedownloader.model.banktivity.ImportResult;
import org.lolobored.quotedownloader.model.banktivity.Security;
import org.lolobored.quotedownloader.model.banktivity.StoredPrice;

class BanktivityCliTest {

  /** Records every command and answers with a canned output. */
  static class FakeRunner implements BanktivityCli.CommandRunner {
    final List<List<String>> commands = new ArrayList<>();
    final List<Boolean> readOnly = new ArrayList<>();
    final List<String> csvSeen = new ArrayList<>();
    String output = "[]";
    IOException failure;

    @Override
    public String run(List<String> command, boolean readOnlyCall) throws IOException {
      commands.add(command);
      readOnly.add(readOnlyCall);
      int file = command.indexOf("--file");
      if (file >= 0) {
        csvSeen.add(Files.readString(Path.of(command.get(file + 1))));
      }
      if (failure != null) {
        throw failure;
      }
      return output;
    }
  }

  @Test
  void parsesSecuritiesList() {
    FakeRunner runner = new FakeRunner();
    runner.output =
        "[{\"currency\":\"GBP\",\"id\":57,\"name\":\"RLP DFL Growth\",\"securityType\":1,"
            + "\"symbol\":\"rdfl\",\"uniqueId\":\"X\"},"
            + "{\"currency\":\"SGD\",\"id\":44,\"name\":\"dbs\",\"symbol\":\"d05.si\"}]";

    List<Security> securities = new BanktivityCli(runner, "cli", null).securities();

    assertThat(securities)
        .containsExactly(
            new Security("rdfl", "RLP DFL Growth", "GBP"), new Security("d05.si", "dbs", "SGD"));
    assertThat(runner.commands.get(0))
        .containsExactly("cli", "securities", "list", "--format", "compact");
  }

  @Test
  void importWritesDateCloseCsvAndParsesCounts() {
    FakeRunner runner = new FakeRunner();
    runner.output =
        "{\"securitySymbol\":\"rdfl\",\"imported\":1,\"updated\":2,\"skipped\":3,"
            + "\"totalPrices\":9}";
    Map<LocalDate, BigDecimal> prices = new LinkedHashMap<>();
    prices.put(LocalDate.of(2026, 12, 28), new BigDecimal("0.933000"));
    prices.put(LocalDate.of(2026, 12, 29), new BigDecimal("1.5E+1"));

    ImportResult result = new BanktivityCli(runner, "cli", null).importPrices("rdfl", prices);

    assertThat(result).isEqualTo(new ImportResult(1, 2, 3));
    assertThat(runner.csvSeen.get(0)).isEqualTo("date,close\n2026-12-28,0.933\n2026-12-29,15\n");
    List<String> command = runner.commands.get(0);
    assertThat(command.subList(0, 5))
        .containsExactly("cli", "securities", "import-prices", "--symbol", "rdfl");
    assertThat(command).contains("--update-existing");
    assertThat(Files.exists(Path.of(command.get(command.indexOf("--file") + 1)))).isFalse();
  }

  @Test
  void readsTheLatestPriceUpToADate() {
    FakeRunner runner = new FakeRunner();
    runner.output = "[{\"closePrice\":61.629999999999995,\"date\":\"2026-12-28\",\"id\":1}]";
    BanktivityCli cli = new BanktivityCli(runner, "cli", null);

    assertThat(cli.latestPrice("d05.si", LocalDate.of(2026, 12, 30)))
        .contains(
            new StoredPrice(LocalDate.of(2026, 12, 28), new BigDecimal("61.629999999999995")));
    assertThat(runner.commands.get(0))
        .containsExactly(
            "cli",
            "securities",
            "prices",
            "--symbol",
            "d05.si",
            "--end-date",
            "2026-12-30",
            "--limit",
            "1",
            "--format",
            "compact");
    assertThat(runner.readOnly).containsExactly(true);
  }

  @Test
  void noLatestPriceWithoutHistory() {
    assertThat(
            new BanktivityCli(new FakeRunner(), "cli", null)
                .latestPrice("d05.si", LocalDate.of(2026, 12, 30)))
        .isEmpty();
  }

  @Test
  void appendsVaultAndCompactFormat() {
    FakeRunner runner = new FakeRunner();

    new BanktivityCli(runner, "cli", "/v/Ledger.bank8").securities();

    assertThat(runner.commands.get(0))
        .containsSequence("--vault", "/v/Ledger.bank8")
        .containsSequence("--format", "compact");
  }

  @Test
  void readsAreReadOnlyWritesAreNot() {
    FakeRunner runner = new FakeRunner();
    BanktivityCli cli = new BanktivityCli(runner, "cli", null);

    cli.securities();
    runner.output = "{\"imported\":1,\"skipped\":0}";
    cli.importPrices("rdfl", Map.of(LocalDate.of(2026, 12, 29), BigDecimal.ONE));

    assertThat(runner.readOnly).containsExactly(true, false);
  }

  @Test
  void cliFailureBecomesBanktivityException() {
    FakeRunner runner = new FakeRunner();
    runner.failure = new IOException("exit code 1: Security not found: nope");

    assertThatThrownBy(() ->
            new BanktivityCli(runner, "cli", null)
                .importPrices("nope", Map.of(LocalDate.of(2026, 12, 29), BigDecimal.ONE)))
        .isInstanceOf(BanktivityException.class)
        .hasMessageContaining("Security not found: nope");
  }

  @Test
  void recognisesOpenVaultRefusal() {
    assertThat(
            BanktivityCli.isVaultOpen(
                new BanktivityException(
                    "banktivity-cli failed: exit code 1: Banktivity is currently open. Please"
                        + " close Banktivity before making changes",
                    null)))
        .isTrue();
    assertThat(BanktivityCli.isVaultOpen(new BanktivityException("Security not found", null)))
        .isFalse();
  }

  @Test
  void findsTheSingleBanktivity10Vault(@TempDir Path library) throws IOException {
    Path vault = Files.createDirectories(library.resolve("9BD191BF/1.bank8"));
    Files.createDirectories(vault.resolve("StoreContent"));
    Files.createDirectories(library.resolve("empty-id"));

    assertThat(BanktivityCli.resolveVaultPath(null, null, library)).isEqualTo(vault.toString());
    assertThat(BanktivityCli.resolveVaultPath(" ", " ", library)).isEqualTo(vault.toString());
  }

  @Test
  void configuredVaultWinsOverTheOneFound(@TempDir Path library) throws IOException {
    Files.createDirectories(library.resolve("9BD191BF/1.bank8"));

    assertThat(BanktivityCli.resolveVaultPath("/v/option.bank8", "/v/env.bank8", library))
        .isEqualTo("/v/option.bank8");
    assertThat(BanktivityCli.resolveVaultPath(null, "/v/env.bank8", library))
        .isEqualTo("/v/env.bank8");
  }

  @Test
  void neverGuessesBetweenSeveralVaults(@TempDir Path library) throws IOException {
    Files.createDirectories(library.resolve("A/1.bank8"));
    Files.createDirectories(library.resolve("B/1.bank8"));

    assertThat(BanktivityCli.resolveVaultPath(null, null, library)).isNull();
  }

  @Test
  void noVaultFoundLeavesTheChoiceToTheCli(@TempDir Path library) {
    assertThat(BanktivityCli.resolveVaultPath(null, null, library)).isNull();
    assertThat(BanktivityCli.resolveVaultPath(null, null, library.resolve("missing"))).isNull();
  }
}
