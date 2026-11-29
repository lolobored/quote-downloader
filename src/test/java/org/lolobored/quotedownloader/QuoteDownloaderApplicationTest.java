package org.lolobored.quotedownloader;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.chrome.ChromeOptions;

class QuoteDownloaderApplicationTest {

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
  void botProtectedChromeIsVisibleAndHidesAutomationEvenWhenNotHeaded() {
    Map<String, Object> chrome = chromeCaps(QuoteDownloaderApplication.chromeOptions(false, true));

    assertThat(args(chrome))
        .doesNotContain("--headless=new")
        .contains("--disable-blink-features=AutomationControlled");
    assertThat(chrome.get("excludeSwitches")).isEqualTo(List.of("enable-automation"));
  }

  @Test
  void regularChromeIsHeadlessWithoutStealthFlags() {
    Map<String, Object> chrome = chromeCaps(QuoteDownloaderApplication.chromeOptions(false, false));

    assertThat(args(chrome))
        .contains("--headless=new")
        .doesNotContain("--disable-blink-features=AutomationControlled");
    assertThat(chrome).doesNotContainKey("excludeSwitches");
  }

  @Test
  void headedChromeIsVisible() {
    Map<String, Object> chrome = chromeCaps(QuoteDownloaderApplication.chromeOptions(true, false));

    assertThat(args(chrome)).doesNotContain("--headless=new");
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
