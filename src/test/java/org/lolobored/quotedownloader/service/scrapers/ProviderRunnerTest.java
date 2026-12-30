package org.lolobored.quotedownloader.service.scrapers;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.lolobored.quotedownloader.model.Quote;
import org.lolobored.quotedownloader.service.scrapers.ProviderRunner.Result;
import org.lolobored.quotedownloader.service.scrapers.ProviderRunner.Task;

class ProviderRunnerTest {

  @Test
  void providersRunAtTheSameTimeAndQuotesKeepTheConfigOrder() throws Exception {
    // The first provider only ends after the second: impossible one after the other
    CountDownLatch secondDone = new CountDownLatch(1);
    Task first =
        new Task(
            "ocbc",
            () -> {
              assertThat(secondDone.await(5, TimeUnit.SECONDS)).isTrue();
              return List.of(quote("A"));
            });
    Task second =
        new Task(
            "yahoo",
            () -> {
              secondDone.countDown();
              return List.of(quote("B"));
            });

    Result result = ProviderRunner.run(List.of(first, second), false);

    assertThat(result.failures()).isEmpty();
    assertThat(result.quotes()).extracting(Quote::getTickerOrId).containsExactly("A", "B");
  }

  @Test
  void sequentialRunsOneProviderAtATime() throws Exception {
    AtomicInteger running = new AtomicInteger();
    AtomicInteger max = new AtomicInteger();
    Task task =
        new Task(
            "yahoo",
            () -> {
              max.accumulateAndGet(running.incrementAndGet(), Math::max);
              Thread.sleep(50);
              running.decrementAndGet();
              return List.of();
            });

    ProviderRunner.run(List.of(task, task, task), true);

    assertThat(max).hasValue(1);
  }

  @Test
  void failingProviderKeepsTheQuotesOfTheOthers() throws Exception {
    Task failing =
        new Task(
            "ocbc",
            () -> {
              throw new IllegalStateException("Access Denied");
            });
    Task noMessage =
        new Task(
            "royal london",
            () -> {
              throw new IllegalStateException();
            });
    Task working = new Task("yahoo", () -> List.of(quote("B")));

    Result result = ProviderRunner.run(List.of(failing, noMessage, working), false);

    assertThat(result.failures())
        .containsExactly("ocbc: Access Denied", "royal london: IllegalStateException");
    assertThat(result.quotes()).extracting(Quote::getTickerOrId).containsExactly("B");
  }

  @Test
  void threadIsNamedAfterTheProvider() throws Exception {
    Task task = new Task("great eastern", () -> List.of(quote(Thread.currentThread().getName())));

    assertThat(ProviderRunner.run(List.of(task), false).quotes().get(0).getTickerOrId())
        .isEqualTo("great eastern");
  }

  @Test
  void noProviderIsAnEmptyResult() throws Exception {
    Result result = ProviderRunner.run(List.of(), false);

    assertThat(result.quotes()).isEmpty();
    assertThat(result.failures()).isEmpty();
  }

  private static Quote quote(String id) {
    return new Quote(id, id, BigDecimal.ONE, "SGD", LocalDate.now());
  }
}
