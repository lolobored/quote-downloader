package org.lolobored.quotedownloader;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.bonigarcia.wdm.WebDriverManager;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.commons.io.FileUtils;
import org.lolobored.quotedownloader.model.Quote;
import org.lolobored.quotedownloader.model.banktivity.SyncSummary;
import org.lolobored.quotedownloader.model.config.Provider;
import org.lolobored.quotedownloader.service.banktivity.BanktivityCli;
import org.lolobored.quotedownloader.service.banktivity.PendingPrices;
import org.lolobored.quotedownloader.service.banktivity.PriceSyncService;
import org.lolobored.quotedownloader.service.bitwarden.BitwardenService;
import org.lolobored.quotedownloader.service.otp.MessagesOtpReader;
import org.lolobored.quotedownloader.service.scrapers.GreatEasternService;
import org.lolobored.quotedownloader.service.scrapers.OCBCInvestService;
import org.lolobored.quotedownloader.service.scrapers.OpenBrowsers;
import org.lolobored.quotedownloader.service.scrapers.ProviderRunner;
import org.lolobored.quotedownloader.service.scrapers.QuoteProviderService;
import org.lolobored.quotedownloader.service.scrapers.RoyalLondonService;
import org.lolobored.quotedownloader.service.scrapers.YahooFinanceService;
import org.lolobored.quotedownloader.utils.ChromeUserAgent;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.FirefoxOptions;
import org.openqa.selenium.safari.SafariDriver;
import org.openqa.selenium.safari.SafariOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class QuoteDownloaderApplication implements ApplicationRunner {

  @Autowired private YahooFinanceService yahooFinanceService;
  @Autowired private GreatEasternService greatEasternService;
  @Autowired private OCBCInvestService ocbcInvestService;
  @Autowired private RoyalLondonService royalLondonService;
  @Autowired private OpenBrowsers openBrowsers;
  @Autowired private BitwardenService bitwardenService;
  @Autowired private org.lolobored.quotedownloader.service.otp.OtpGate otpGate;

  private static final String YAHOO = "yahoo";
  private static final String GREAT_EASTERN = "great eastern";
  private static final String OCBC_INVEST = "ocbc";
  private static final String ROYAL_LONDON = "royal london";

  // Providers whose bot protection (OCBC: Akamai Bot Manager) answers headless/automated browsers
  // with an "Access Denied" page. With Chrome they run headless with the automation markers hidden
  // and a regular (non-"HeadlessChrome") user-agent; when the installed Chrome version can't be
  // read to build that user-agent, or with Firefox, they run in a visible window instead.
  private static final Set<String> BOT_PROTECTED_PROVIDERS = Set.of(OCBC_INVEST);

  static final int CHROME_BROWSER = 0;
  static final int FIREFOX_BROWSER = 1;
  static final int SAFARI_BROWSER = 2;

  private final Logger logger = LoggerFactory.getLogger(QuoteDownloaderApplication.class);

  public static void main(String[] args) {
    SpringApplication.run(QuoteDownloaderApplication.class, args);
  }

  @Override
  public void run(ApplicationArguments args) throws Exception {
    if (!args.containsOption("json")) {
      logger.error(
          "Option --json is mandatory and should contain the path to the JSON config file");
      System.exit(-1);
    }
    String jsonFilePath = args.getOptionValues("json").get(0);
    logger.info("JSON config [{}]", new File(jsonFilePath).getAbsolutePath());
    if (!new File(jsonFilePath).exists()) {
      logger.error("JSON file does not exist at [{}]", jsonFilePath);
      System.exit(-1);
    }

    File screenshotsDirectory =
        args.containsOption("screenshots")
            ? new File(args.getOptionValues("screenshots").get(0))
            : new File(System.getProperty("user.home"), "Downloads");

    int browserType = CHROME_BROWSER;
    if (args.getOptionValues("browser") != null) {
      browserType =
          switch (args.getOptionValues("browser").get(0).toLowerCase().trim()) {
            case "firefox" -> FIREFOX_BROWSER;
            case "safari" -> SAFARI_BROWSER;
            default -> CHROME_BROWSER;
          };
    }
    boolean headed = args.containsOption("headed");
    if (args.containsOption("otp-file")) {
      otpGate.setFileMode(true);
      logger.info("OTP mode: file-based (/tmp/<provider>-otp.txt)");
    } else {
      logger.info("OTP mode: console (interactive stdin)");
    }
    if (args.containsOption("otp-messages")) {
      otpGate.setMessagesMode(
          new MessagesOtpReader(MessagesOtpReader.DEFAULT_DB),
          Duration.ofSeconds(180),
          Duration.ofSeconds(2));
      logger.info(
          "OTP codes read from the Messages app ({}), falling back to the mode above",
          MessagesOtpReader.DEFAULT_DB);
    }

    switch (browserType) {
      case CHROME_BROWSER -> WebDriverManager.chromedriver().setup();
      case FIREFOX_BROWSER -> WebDriverManager.firefoxdriver().setup();
    }

    ObjectMapper objectMapper = new ObjectMapper();
    List<Provider> providers =
        objectMapper.readValue(
            Files.readString(Path.of(jsonFilePath)), new TypeReference<List<Provider>>() {});

    // Checked before any login, so a wrong symbol doesn't cost a round of OTPs
    Path pendingFile = Path.of(jsonFilePath).toAbsolutePath().resolveSibling("pending-prices.json");
    PriceSyncService priceSync =
        new PriceSyncService(
            BanktivityCli.create(
                optionValue(args, "banktivity-cli"), optionValue(args, "banktivity-vault")),
            new PendingPrices(pendingFile),
            new BufferedReader(new InputStreamReader(System.in)));
    priceSync.validate(providers);

    boolean anyEnabledProviderUsesBitwarden =
        providers.stream()
            .filter(Provider::isEnabled)
            .anyMatch(p -> p.getBitwardenItemName() != null && !p.getBitwardenItemName().isEmpty());
    if (anyEnabledProviderUsesBitwarden) {
      bitwardenService.checkVaultAccess();
    }
    for (Provider provider : providers) {
      if (provider.isEnabled()) {
        bitwardenService.resolveCredentials(provider);
      }
    }

    String regularUserAgent = null;
    if (browserType == CHROME_BROWSER
        && !headed
        && providers.stream().anyMatch(p -> p.isEnabled() && isBotProtected(p.getName()))) {
      regularUserAgent = ChromeUserAgent.detect().orElse(null);
      if (regularUserAgent == null) {
        logger.warn(
            "Could not read the installed Chrome version: bot-protected providers will run in a"
                + " visible window");
      }
    }

    final int finalBrowserType = browserType;
    final String finalUserAgent = regularUserAgent;
    List<ProviderRunner.Task> tasks = new ArrayList<>();
    for (Provider provider : providers) {
      if (!provider.isEnabled()) {
        logger.info("Skipping disabled provider [{}]", provider.getName());
        continue;
      }
      QuoteProviderService service = resolveService(provider.getName());
      if (service == null) {
        logger.warn("No service registered for provider [{}] — skipping", provider.getName());
        continue;
      }
      tasks.add(
          new ProviderRunner.Task(
              provider.getName(),
              () ->
                  fetchQuotes(
                      service,
                      provider,
                      () ->
                          createWebDriver(
                              finalBrowserType,
                              headed,
                              isBotProtected(provider.getName()),
                              finalUserAgent),
                      screenshotsDirectory)));
    }

    boolean sequential = runsSequentially(args.containsOption("sequential"), browserType);
    logger.info(
        "Fetching quotes from {} providers {}",
        tasks.size(),
        sequential ? "one at a time" : "in parallel");
    ProviderRunner.Result result = ProviderRunner.run(tasks, sequential);
    if (openBrowsers.isClosing()) {
      logger.warn("Run interrupted — nothing written to Banktivity");
      return;
    }
    List<Quote> quotes = result.quotes();
    List<String> failures = result.failures();

    if (!failures.isEmpty()) {
      logger.error("╔══════════════════════════════════════╗");
      logger.error("║       QUOTE FETCH FAILURES           ║");
      logger.error("╠══════════════════════════════════════╣");
      failures.forEach(f -> logger.error("║  ✗ {}", f));
      logger.error("╚══════════════════════════════════════╝");
    }

    // Runs even when every provider failed: prices pending from an earlier run still go in
    SyncSummary summary = priceSync.sync(quotes);
    logger.info(
        "Banktivity: {} prices imported, {} updated, {} unchanged, {} pending, {} funds"
            + " without banktivitySymbol",
        summary.imported(),
        summary.updated(),
        summary.unchanged(),
        summary.pending(),
        summary.notLinked());

    if (quotes.isEmpty() && !failures.isEmpty()) {
      throw new RuntimeException("All providers failed — no quotes fetched");
    }
  }

  private List<Quote> fetchQuotes(
      QuoteProviderService service,
      Provider provider,
      Supplier<WebDriver> browser,
      File screenshotsDirectory)
      throws Exception {
    WebDriver driver = service.requiresWebDriver() ? openBrowsers.open(browser) : null;
    try {
      List<Quote> quotes = service.fetchQuotes(driver, provider);
      PriceSyncService.linkSymbols(quotes, provider);
      return quotes;
    } catch (Exception e) {
      if (driver != null && !openBrowsers.isClosing()) {
        saveErrorScreenshot(driver, provider.getName(), screenshotsDirectory);
      }
      throw e;
    } finally {
      if (driver != null) {
        openBrowsers.close(driver);
      }
    }
  }

  /** Safari only allows one automated session at a time. */
  static boolean runsSequentially(boolean sequentialOption, int browserType) {
    return sequentialOption || browserType == SAFARI_BROWSER;
  }

  private static String optionValue(ApplicationArguments args, String name) {
    List<String> values = args.getOptionValues(name);
    return values == null || values.isEmpty() ? null : values.get(0);
  }

  private QuoteProviderService resolveService(String providerName) {
    return switch (providerName.toLowerCase()) {
      case YAHOO -> yahooFinanceService;
      case GREAT_EASTERN -> greatEasternService;
      case OCBC_INVEST -> ocbcInvestService;
      case ROYAL_LONDON -> royalLondonService;
      default -> null;
    };
  }

  static boolean isBotProtected(String providerName) {
    return BOT_PROTECTED_PROVIDERS.contains(providerName.toLowerCase());
  }

  /**
   * Bot-protected providers only run headless when a regular user-agent is available to replace the
   * "HeadlessChrome" one.
   */
  static boolean runsHeadless(boolean headed, boolean botProtected, String regularUserAgent) {
    return !headed && (!botProtected || regularUserAgent != null);
  }

  static ChromeOptions chromeOptions(
      boolean headed, boolean botProtected, String regularUserAgent) {
    ChromeOptions opts = new ChromeOptions();
    boolean headless = runsHeadless(headed, botProtected, regularUserAgent);
    if (headless) {
      opts.addArguments("--headless=new");
    }
    opts.addArguments(
        "--window-size=1280,900",
        "--disable-popup-blocking",
        "--disable-features=FedCm,FedCmWithoutWellKnownEnforcement",
        "--no-first-run",
        "--no-default-browser-check",
        "--incognito");
    if (botProtected) {
      // No navigator.webdriver flag / "controlled by automated software" switch
      opts.addArguments("--disable-blink-features=AutomationControlled");
      opts.setExperimentalOption("excludeSwitches", List.of("enable-automation"));
      if (headless) {
        opts.addArguments("--user-agent=" + regularUserAgent);
      }
    }
    return opts;
  }

  private WebDriver createWebDriver(
      int browserType, boolean headed, boolean botProtected, String regularUserAgent) {
    return switch (browserType) {
      case CHROME_BROWSER ->
          new ChromeDriver(chromeOptions(headed, botProtected, regularUserAgent));
      case FIREFOX_BROWSER -> {
        FirefoxOptions opts = new FirefoxOptions();
        if (!headed && !botProtected) {
          opts.addArguments("--headless");
        }
        yield new FirefoxDriver(opts);
      }
      default -> new SafariDriver(new SafariOptions());
    };
  }

  private void saveErrorScreenshot(WebDriver driver, String providerName, File screenshotsDir) {
    try {
      File screenshot = ((TakesScreenshot) driver).getScreenshotAs(OutputType.FILE);
      String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
      File dest = new File(screenshotsDir, "error-" + providerName + "-" + timestamp + ".png");
      FileUtils.copyFile(screenshot, dest);
      logger.error("Screenshot for [{}] saved to: {}", providerName, dest.getAbsolutePath());
    } catch (Exception e) {
      logger.warn("Could not take error screenshot for [{}]: {}", providerName, e.getMessage());
    }
  }
}
