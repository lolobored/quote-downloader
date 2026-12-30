package org.lolobored.quotedownloader.service.scrapers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.lolobored.quotedownloader.model.Quote;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Scrapes the providers, all at the same time or one after the other. */
public final class ProviderRunner {

  private static final Logger logger = LoggerFactory.getLogger(ProviderRunner.class);

  public record Task(String provider, Callable<List<Quote>> fetch) {}

  /** Quotes and failure messages, both in the order of the tasks. */
  public record Result(List<Quote> quotes, List<String> failures) {}

  private ProviderRunner() {}

  /** A failing provider is reported in the result and doesn't stop the others. */
  public static Result run(List<Task> tasks, boolean sequential) throws InterruptedException {
    List<Quote> quotes = new ArrayList<>();
    List<String> failures = new ArrayList<>();
    if (tasks.isEmpty()) {
      return new Result(quotes, failures);
    }
    ExecutorService executor = Executors.newFixedThreadPool(sequential ? 1 : tasks.size());
    try {
      List<Future<List<Quote>>> futures =
          executor.invokeAll(tasks.stream().map(ProviderRunner::named).toList());
      for (int i = 0; i < tasks.size(); i++) {
        String provider = tasks.get(i).provider();
        try {
          quotes.addAll(futures.get(i).get());
        } catch (ExecutionException e) {
          Throwable cause = e.getCause();
          String msg =
              cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
          failures.add(provider + ": " + msg);
        }
      }
    } finally {
      executor.shutdownNow();
    }
    return new Result(quotes, failures);
  }

  /** Names the thread after the provider: the log pattern prints it on every line. */
  private static Callable<List<Quote>> named(Task task) {
    return () -> {
      Thread.currentThread().setName(task.provider());
      try {
        return task.fetch().call();
      } catch (Throwable t) {
        logger.error("Provider [{}] failed", task.provider(), t);
        throw t;
      }
    };
  }
}
