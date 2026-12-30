# Parallel Providers Implementation Plan

**Goal:** Scrape all providers at the same time.

**Architecture:** `ProviderRunner` runs one task per provider on named threads and returns quotes and
failures in config order. `OpenBrowsers` tracks browsers so they are closed on Ctrl-C. `OtpGate`
locks only the terminal prompt.

**Spec:** `docs/superpowers/specs/2026-12-30-parallel-providers-design.md`

## Review Focus

- Second provider's SMS arrives while the first still waits: both get their code.
- One provider fails: the others' quotes are kept.
- Ctrl-C mid-run: browsers closed, no Banktivity write, no new browser opened.
- Providers finish in another order than the config: quotes keep config order.

## Tasks

- [x] **1. OTP:** `OtpGate.requestOtp` reads Messages and files without the lock, the console with it;
  `MessagesOtpReader.findCode` is synchronized. Tests: `OtpGateTest`, `MessagesOtpReaderTest`.
- [x] **2. `ProviderRunner`:** `static Result run(List<Task> tasks, boolean sequential)`, with
  `Task(String provider, Callable<List<Quote>> fetch)` and
  `Result(List<Quote> quotes, List<String> failures)`. Test: `ProviderRunnerTest`.
- [x] **3. `OpenBrowsers`:** `open(Supplier<WebDriver>)`, `close`, `isClosing`, `@PreDestroy closeAll`; used by the
  application and by `YahooFinanceServiceImpl`. Test: `OpenBrowsersTest`.
- [x] **4. Wiring:** application uses both, `--sequential` option, README.
