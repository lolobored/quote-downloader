package org.lolobored.quotedownloader;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.chrome.ChromeOptions;

class QuoteDownloaderApplicationTest {

  private static final String USER_AGENT =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko)"
          + " Chrome/158.0.0.0 Safari/537.36";

  @Test
  void contextLoads() {}

  @Test
  void ocbcIsBotProtected() {
    assertThat(QuoteDownloaderApplication.isBotProtected("ocbc")).isTrue();
    assertThat(QuoteDownloaderApplication.isBotProtected("OCBC")).isTrue();
  }

  @Test
  void otherProvidersAreNotBotProtected() {
    for (String provider : List.of("yahoo", "great eastern", "royal london")) {
      assertThat(QuoteDownloaderApplication.isBotProtected(provider)).as(provider).isFalse();
    }
  }

  @Test
  void botProtectedChromeIsHeadlessWithRegularUserAgentAndHiddenAutomation() {
    Map<String, Object> chrome =
        chromeCaps(QuoteDownloaderApplication.chromeOptions(false, true, USER_AGENT));

    assertThat(args(chrome))
        .contains("--headless=new")
        .contains("--user-agent=" + USER_AGENT)
        .contains("--disable-blink-features=AutomationControlled");
    assertThat(chrome.get("excludeSwitches")).isEqualTo(List.of("enable-automation"));
  }

  @Test
  void botProtectedChromeIsVisibleWhenNoUserAgentIsAvailable() {
    Map<String, Object> chrome =
        chromeCaps(QuoteDownloaderApplication.chromeOptions(false, true, null));

    assertThat(args(chrome))
        .doesNotContain("--headless=new")
        .noneMatch(a -> a.startsWith("--user-agent="))
        .contains("--disable-blink-features=AutomationControlled");
    assertThat(chrome.get("excludeSwitches")).isEqualTo(List.of("enable-automation"));
  }

  @Test
  void headedBotProtectedChromeIsVisibleWithBrowserUserAgent() {
    Map<String, Object> chrome =
        chromeCaps(QuoteDownloaderApplication.chromeOptions(true, true, USER_AGENT));

    assertThat(args(chrome))
        .doesNotContain("--headless=new")
        .noneMatch(a -> a.startsWith("--user-agent="))
        .contains("--disable-blink-features=AutomationControlled");
  }

  @Test
  void regularChromeIsHeadlessWithoutStealthFlags() {
    Map<String, Object> chrome =
        chromeCaps(QuoteDownloaderApplication.chromeOptions(false, false, USER_AGENT));

    assertThat(args(chrome))
        .contains("--headless=new")
        .noneMatch(a -> a.startsWith("--user-agent="))
        .doesNotContain("--disable-blink-features=AutomationControlled");
    assertThat(chrome).doesNotContainKey("excludeSwitches");
  }

  @Test
  void headedChromeIsVisible() {
    Map<String, Object> chrome =
        chromeCaps(QuoteDownloaderApplication.chromeOptions(true, false, null));

    assertThat(args(chrome)).doesNotContain("--headless=new");
  }

  @Test
  void providersRunInParallelUnlessAskedOrWithSafari() {
    int chrome = QuoteDownloaderApplication.CHROME_BROWSER;
    int safari = QuoteDownloaderApplication.SAFARI_BROWSER;

    assertThat(QuoteDownloaderApplication.runsSequentially(false, chrome)).isFalse();
    assertThat(QuoteDownloaderApplication.runsSequentially(true, chrome)).isTrue();
    assertThat(QuoteDownloaderApplication.runsSequentially(false, safari)).isTrue();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> chromeCaps(ChromeOptions opts) {
    return (Map<String, Object>) opts.asMap().get(ChromeOptions.CAPABILITY);
  }

  @SuppressWarnings("unchecked")
  private static List<String> args(Map<String, Object> chrome) {
    return (List<String>) chrome.get("args");
  }
}
