# Banktivity Price Sync Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Write scraped prices into Banktivity through `banktivity-cli` instead of an Excel file.

**Architecture:** A `BanktivityCli` wrapper runs the CLI through an injectable command runner (as
in bank-statements). `PendingPrices` persists unsynced prices next to `quotes.json`.
`PriceSyncService` validates symbols at startup and, after scraping, imports prices per symbol,
prompting when Banktivity is open. Excel code is removed.

**Tech Stack:** Java 25, Spring Boot 4, Jackson, JUnit 5 + AssertJ.

**Spec:** `docs/superpowers/specs/2026-12-30-banktivity-price-sync-design.md`

## Global Constraints

- Java via SDKMAN `25.0.3-amzn` before any Gradle command.
- Writes only via `securities import-prices`; reads via `securities list`, with
  `BANKTIVITY_STORE_READ_ONLY=1` for reads.
- CLI default path: `~/.local/bin/banktivity-cli` if executable, else `banktivity-cli`.
- Pending file: `pending-prices.json` in the directory of the `--json` file.
- Open-vault refusal is recognised by the CLI error containing `currently open`.
- Prompt copy: `Banktivity is open — quit it and press Enter to sync prices, or type s to skip:`
- README and tests updated with every change.

## Review Focus

- Symbol case differs between `quotes.json` and Banktivity (`D05.SI` vs `d05.si`) → accepted.
- Pending file is corrupt/unreadable → warn, keep the file aside (`.corrupt`), sync new prices.
- Same symbol scraped twice on one day (re-run) → one CSV row per date, last price wins.
- All providers fail but pending prices exist → pending prices are still imported.
- No stdin (launchd) while Banktivity is open → no hang; prices go pending.

---

### Task 1: `BanktivityCli` wrapper

**Files:**
- Create: `src/main/java/org/lolobored/quotedownloader/service/banktivity/BanktivityCli.java`
- Create: `.../service/banktivity/BanktivityException.java`, `.../model/banktivity/Security.java`
  (record `symbol, name, currency`), `.../model/banktivity/ImportResult.java` (record
  `imported, skipped`)
- Test: `src/test/java/org/lolobored/quotedownloader/service/banktivity/BanktivityCliTest.java`

**Interfaces — Produces:**
- `BanktivityCli(CommandRunner runner, String cliPath, String vaultPath)`;
  `interface CommandRunner { String run(List<String> command, boolean readOnly) throws IOException; }`
- `static BanktivityCli create(String cliPath, String vaultPath)` (real process runner, defaults)
- `List<Security> securities()`
- `ImportResult importPrices(String symbol, Map<LocalDate, BigDecimal> prices)` — writes temp CSV
  `date,close`, deletes it after
- `static boolean isVaultOpen(BanktivityException e)`

- [ ] Tests: `parsesSecuritiesList`, `importWritesDateCloseCsvAndParsesCounts` (fake runner reads
  the `--file` CSV: header `date,close`, rows `2026-12-29,0.933`; price printed with
  `toPlainString`), `appendsVaultAndCompactFormat`, `readsAreReadOnlyWritesAreNot`,
  `cliFailureBecomesBanktivityException`, `recognisesOpenVaultRefusal`.
- [ ] Run, see compile failure; implement; run green; commit.

### Task 2: `PendingPrices`

**Files:** Create `.../service/banktivity/PendingPrices.java`; record
`.../model/banktivity/PendingPrice(String symbol, LocalDate date, BigDecimal price)`; test
`PendingPricesTest`.

**Interfaces — Produces:** `PendingPrices(Path file)`; `List<PendingPrice> load()`;
`void save(List<PendingPrice> prices)` (deletes the file when empty).

- [ ] Tests: `missingFileIsEmpty`, `roundTripsPrices`, `savingEmptyDeletesFile`,
  `corruptFileIsMovedAsideAndEmpty`.
- [ ] Red, implement (Jackson + JavaTimeModule-free: dates as ISO strings), green, commit.

### Task 3: `PriceSyncService`

**Files:** Create `.../service/banktivity/PriceSyncService.java`; add `banktivitySymbol` to
`Fund`, `banktivitySymbol` to `Quote`; test `PriceSyncServiceTest`.

**Interfaces — Consumes:** Tasks 1–2. **Produces:**
- `PriceSyncService(BanktivityCli cli, PendingPrices pending, BufferedReader stdin)`
- `void validate(List<Provider> providers)` — throws `BanktivityException` listing unknown
  symbols and Banktivity's symbols; warns on currency mismatch; no CLI call when no fund has a
  symbol
- `static void linkSymbols(List<Quote> quotes, Provider provider)` — sets `Quote.banktivitySymbol`
  from the fund with the same `fundId`
- `SyncSummary sync(List<Quote> quotes)` — record `imported, alreadyThere, pending, notLinked`

- [ ] Tests: `unknownSymbolFailsValidationListingKnownSymbols`, `symbolMatchIsCaseInsensitive`,
  `noSymbolsSkipsCli`, `linksQuoteToFundSymbol`, `importsOneCallPerSymbol`,
  `mergesPendingFirstNewPriceWins`, `openVaultPromptsThenRetries` (stdin `"\n"`, first call
  throws open refusal, second succeeds), `skipAnswerKeepsPricesPending` (stdin `"s\n"`),
  `endOfInputKeepsPricesPending` (empty stdin), `otherCliErrorKeepsPricesPending`,
  `successClearsPendingFile`, `quotesWithoutSymbolCountAsNotLinked`.
- [ ] Red, implement, green, commit.

### Task 4: Wire into the app, drop Excel, docs

**Files:** Modify `QuoteDownloaderApplication.java`, `build.gradle` (remove POI), delete
`service/excel/**` and `ExcelServiceImplTest`, update `README.md`, `quotes.json.sample`,
`download-quotes` (nothing passes `--output`; check).

- [ ] App: options `--banktivity-cli=`, `--banktivity-vault=`; remove `--output`; build
  `PriceSyncService` with `PendingPrices(<json dir>/pending-prices.json)`; `validate` after config
  load, before Bitwarden; `linkSymbols` after each provider; `sync` at the end even when all
  providers failed (then still exit non-zero if all failed); log the summary.
- [ ] README: replace Excel section with "Banktivity price sync"; options; `banktivitySymbol`
  field; pending file; Banktivity-open prompt; remove POI/Excel mentions.
- [ ] Full `./gradlew spotlessCheck test` green; commit.

### Task 5: User config

- [ ] Back up `~/.perso/banktivity/quotes.json`, add `banktivitySymbol` per the spec's list,
  validate symbols with the built jar's startup check (no scraping: run validation through
  `PriceSyncService.validate` in a scratch check against the real CLI, read-only).
