# Banktivity price sync (replaces the Excel output)

## Why

Prices were scraped into `quotes.xlsx`, then typed into Banktivity by hand. The tool now writes
them into Banktivity's price history itself, through `banktivity-cli` (the same CLI bank-statements
uses for duplicate detection). With that, the Excel file has no purpose left and is dropped.

## Goals

- Every scraped price lands in Banktivity for the run date, without manual entry.
- A misconfigured symbol is caught at startup, before any login or OTP.
- No price is lost when Banktivity can't be written (open, CLI error): it is retried next run.

Changed since: a price Banktivity already has for that date is now replaced when it differs
(`import-prices --update-existing`), so the last run of the day wins. It was a non-goal at first.

Changed since (2027-01-02): a price equal to the security's latest one in Banktivity, on or before
its date, is not written, so days without a change get no entry. The latest price is read with
`securities prices` (read-only) and compared within 1e-9, as the CLI does, because Banktivity stores
binary floats. Pending prices are compared oldest first, each with the one before. If the read
fails, the price is written anyway. Alternatives dropped: a local file of last prices (misses edits
made in Banktivity) and a new `banktivity-cli` flag (a change and release in a second repo).

Non-goals: creating securities; the price's valuation date as shown by a
portal (prices keep the run date, as entered by hand today).

Anti-goal: corrupting the vault. Writes only go through `securities import-prices`, which refuses
while Banktivity holds the vault open.

## Approaches

- **A. Sync step in the Java tool (picked).** Same pattern as bank-statements: a CLI wrapper
  service, tested with a fake command runner; startup validation is possible.
- B. Sync in the `download-quotes` bash script from the Excel file: fragile parsing, untestable,
  no startup check. Dropped.
- C. Separate `--sync-only` command: not needed once pending prices are retried automatically.

## Design

- `quotes.json`: each fund gets an optional `banktivitySymbol` (matched case-insensitively, as the
  CLI does). Funds without one are scraped but not synced (logged).
- Startup: if any enabled fund has a `banktivitySymbol`, `securities list` is read and every symbol
  checked; unknown symbols stop the run, listing Banktivity's symbols. A currency differing from
  the security's is a warning.
- After scraping: prices are grouped by symbol, merged with the pending file (pending first; a new
  price for the same symbol and date wins), and imported with one `securities import-prices` call
  per symbol (CSV `date,close`). The CLI's `imported`/`skipped` counts give the summary:
  imported, already in Banktivity, left pending.
- Banktivity open (the CLI's "Banktivity is currently open" refusal): the run asks
  "Quit Banktivity and press Enter, or type s to skip", and retries. Skip, end of input, or any
  other CLI error → those prices go to the pending file.
- Pending file: `pending-prices.json` next to `quotes.json` (`[{symbol, date, price}]`). Imported
  first on the next run; deleted once empty.
- New options, as in bank-statements: `--banktivity-cli=<path>` (default
  `~/.local/bin/banktivity-cli` if executable, else `banktivity-cli` on the PATH) and
  `--banktivity-vault=<path>`.
- Removed: `ExcelService` and its tests, Apache POI, `--output`.
- README and `quotes.json.sample` updated; the user's `~/.perso/banktivity/quotes.json` gets the
  symbols: Yahoo tickers lowercased (`d05.si` …), Great Eastern `glada`, `glgd`, `glmsif`, `glus`,
  OCBC `ftif`, `lglo`, `lgeq`, `minc-2`, Royal London `rdfl`.

## Left to the builder

Class names and layout; log wording; how the quote → fund link is made (provider + `fundId`).
