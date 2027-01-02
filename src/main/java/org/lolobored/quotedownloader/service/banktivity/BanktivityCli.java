package org.lolobored.quotedownloader.service.banktivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.lolobored.quotedownloader.model.banktivity.ImportResult;
import org.lolobored.quotedownloader.model.banktivity.Security;
import org.lolobored.quotedownloader.model.banktivity.StoredPrice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs banktivity-cli (github.com/lolobored/banktivity-swift-mcp). Reads run with {@code
 * BANKTIVITY_STORE_READ_ONLY=1}; the only write is {@code securities import-prices}, which the CLI
 * refuses while Banktivity has the vault open.
 */
public class BanktivityCli {

  private static final Logger logger = LoggerFactory.getLogger(BanktivityCli.class);

  static final String DEFAULT_CLI_NAME = "banktivity-cli";
  private static final String VAULT_ENV = "BANKTIVITY_FILE_PATH";
  private static final long TIMEOUT_SECONDS = 60;

  /** Where Banktivity 10 keeps its vaults, as {@code <vault id>/<n>.bank8}. */
  private static final Path BANKTIVITY_10_LIBRARY =
      Path.of(
          System.getProperty("user.home"),
          "Library/Group Containers/group.com.iggsoftware.banktivity.library",
          "IGGFinance/production/Documents");

  /** Runs a command and returns its standard output. */
  @FunctionalInterface
  public interface CommandRunner {
    String run(List<String> command, boolean readOnly) throws IOException;
  }

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final CommandRunner runner;
  private final String cliPath;
  private final String vaultPath;

  public BanktivityCli(CommandRunner runner, String cliPath, String vaultPath) {
    this.runner = runner;
    this.cliPath = cliPath;
    this.vaultPath = vaultPath != null && !vaultPath.isBlank() ? vaultPath : null;
  }

  /** A CLI running real processes; a null or blank path means the default location. */
  public static BanktivityCli create(String cliPath, String vaultPath) {
    return new BanktivityCli(
        BanktivityCli::runProcess,
        cliPath != null && !cliPath.isBlank() ? cliPath : defaultCliPath(),
        resolveVaultPath(vaultPath, System.getenv(VAULT_ENV), BANKTIVITY_10_LIBRARY));
  }

  /**
   * The configured vault, else the environment's, else the one vault in the Banktivity 10 library.
   * Not every banktivity-cli build looks there itself. Null, which leaves the CLI to report the
   * missing vault, when there is none or several: prices must not go into a guessed vault.
   */
  static String resolveVaultPath(String configured, String fromEnvironment, Path library) {
    if (configured != null && !configured.isBlank()) {
      return configured;
    }
    if (fromEnvironment != null && !fromEnvironment.isBlank()) {
      return fromEnvironment;
    }
    if (!Files.isDirectory(library)) {
      return null;
    }
    List<String> vaults;
    try (Stream<Path> paths = Files.walk(library, 2)) {
      vaults =
          paths
              .filter(p -> p.getFileName().toString().endsWith(".bank8") && Files.isDirectory(p))
              .map(Path::toString)
              .sorted()
              .toList();
    } catch (IOException | UncheckedIOException e) {
      logger.warn("Could not look for a Banktivity vault in {}: {}", library, e.getMessage());
      return null;
    }
    if (vaults.size() > 1) {
      logger.warn("Several Banktivity vaults found, pick one with --banktivity-vault: {}", vaults);
    }
    return vaults.size() == 1 ? vaults.get(0) : null;
  }

  public List<Security> securities() {
    List<Security> securities = new ArrayList<>();
    for (JsonNode s : call(true, "securities", "list")) {
      securities.add(
          new Security(
              s.path("symbol").asText(), s.path("name").asText(), s.path("currency").asText()));
    }
    return securities;
  }

  /** The most recent price Banktivity has for a security on or before a date. */
  public Optional<StoredPrice> latestPrice(String symbol, LocalDate date) {
    JsonNode prices =
        call(
            true,
            "securities",
            "prices",
            "--symbol",
            symbol,
            "--end-date",
            date.toString(),
            "--limit",
            "1");
    if (prices.isEmpty()) {
      return Optional.empty();
    }
    JsonNode latest = prices.get(0);
    return Optional.of(
        new StoredPrice(
            LocalDate.parse(latest.path("date").asText()),
            new BigDecimal(latest.path("closePrice").asText())));
  }

  /** Imports one price per date, replacing the price Banktivity has for a date if it differs. */
  public ImportResult importPrices(String symbol, Map<LocalDate, BigDecimal> prices) {
    StringBuilder csv = new StringBuilder("date,close\n");
    new TreeMap<>(prices)
        .forEach((date, price) ->
            csv.append(date)
                .append(',')
                .append(price.stripTrailingZeros().toPlainString())
                .append('\n'));
    Path file = null;
    try {
      file = Files.createTempFile("banktivity-prices-", ".csv");
      Files.writeString(file, csv.toString());
      JsonNode result =
          call(
              false,
              "securities",
              "import-prices",
              "--symbol",
              symbol,
              "--file",
              file.toString(),
              "--update-existing");
      return new ImportResult(
          result.path("imported").asInt(),
          result.path("updated").asInt(),
          result.path("skipped").asInt());
    } catch (IOException e) {
      throw new BanktivityException("could not write the price CSV: " + e.getMessage(), e);
    } finally {
      if (file != null) {
        file.toFile().delete();
      }
    }
  }

  /** Whether the CLI refused a write because Banktivity has the vault open. */
  public static boolean isVaultOpen(BanktivityException e) {
    return e.getMessage() != null && e.getMessage().contains("currently open");
  }

  private JsonNode call(boolean readOnly, String... arguments) {
    List<String> command = new ArrayList<>();
    command.add(cliPath);
    command.addAll(List.of(arguments));
    if (vaultPath != null) {
      command.add("--vault");
      command.add(vaultPath);
    }
    command.add("--format");
    command.add("compact");
    try {
      return objectMapper.readTree(runner.run(command, readOnly));
    } catch (IOException e) {
      throw new BanktivityException(
          "banktivity-cli failed (" + String.join(" ", arguments) + "): " + e.getMessage(), e);
    }
  }

  static String defaultCliPath() {
    // launchd jobs don't have ~/.local/bin on their PATH, where the CLI is installed
    File local = new File(System.getProperty("user.home"), ".local/bin/" + DEFAULT_CLI_NAME);
    return local.canExecute() ? local.getAbsolutePath() : DEFAULT_CLI_NAME;
  }

  private static String runProcess(List<String> command, boolean readOnly) throws IOException {
    ProcessBuilder builder = new ProcessBuilder(command);
    if (readOnly) {
      builder.environment().put("BANKTIVITY_STORE_READ_ONLY", "1");
    }
    File stderrFile = File.createTempFile("banktivity-cli", ".err");
    builder.redirectError(stderrFile);
    try {
      Process process = builder.start();
      String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new IOException("timed out after " + TIMEOUT_SECONDS + "s");
      }
      if (process.exitValue() != 0) {
        String stderr = Files.readString(stderrFile.toPath()).trim();
        throw new IOException(
            "exit code " + process.exitValue() + ": " + (stderr.isEmpty() ? stdout : stderr));
      }
      return stdout;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", e);
    } finally {
      stderrFile.delete();
    }
  }
}
