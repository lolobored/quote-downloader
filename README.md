# quote-downloader

A headless browser scraper that fetches daily investment fund prices from multiple financial portals and writes them to a single Excel workbook. Built for personal use with [Banktivity](https://www.banktivity.com/).

## Supported providers

| Provider | Auth | Method |
|---|---|---|
| **Yahoo Finance** | None | Headless Chrome — price element detected before full page load (~2s per ticker) |
| **OCBC Invest** | Username + password + push notification | Headless Chrome with automation markers hidden and a regular Chrome user-agent — OCBC's Akamai bot protection answers the `HeadlessChrome` user-agent with "Access Denied" (see below) |
| **Great Eastern** | SSO username + password + SMS OTP | Headless Chrome |
| **Royal London** | Username + password + SMS OTP | Headless Chrome |

Credentials are fetched from [Bitwarden](https://bitwarden.com/) at runtime — nothing is stored in the config file.

## Prerequisites

- Java 25 (via [SDKMAN](https://sdkman.io/): `sdk install java 25-amzn` — `download-quotes` runs the jar with `~/.sdkman/candidates/java/25-amzn`)
- [Bitwarden CLI](https://bitwarden.com/help/cli/) (`brew install bitwarden-cli`)
- [GitHub CLI](https://cli.github.com/) for auto-update (`brew install gh`)
- Google Chrome (for headless scraping of browser-based providers)

## Configuration

Create a `quotes.json` file (not committed — keep it private). See `quotes.json.sample` for the full structure:

```json
[
  {
    "name": "yahoo",
    "enabled": true,
    "funds": [
      { "fundId": "D05.SI", "fundName": "DBS Group Holdings", "currency": "SGD" }
    ]
  },
  {
    "name": "great eastern",
    "connectionUrl": "https://uip.greateasternlife.com/econnect-new/#/login",
    "bitwardenItemName": "sso-sgmob.greateasternlife.com",
    "otpSender": "GE-LIFE",
    "otpKeyword": "One-Time Password",
    "waitTime": 120,
    "enabled": true,
    "funds": [
      {
        "portfolioName": "0123456789",
        "fundId": "GreatLink Multi-Sector Income Fund",
        "fundName": "GreatLink Multi-Sector Income Fund",
        "currency": "SGD"
      }
    ]
  }
]
```

Fields:
- `name` — one of `yahoo`, `ocbc`, `great eastern`, `royal london`
- `bitwardenItemName` — Bitwarden item whose username/password will be used
- `waitTime` — Selenium wait timeout in seconds (default 120; increase for slow portals)
- `portfolioName` — policy or portfolio identifier used to navigate to the right page
- `fundId` — Yahoo: the ticker (e.g. `D05.SI`); other providers: substring of the fund name as shown on the portal (used to match rows)
- `otpSender` — sender of the provider's OTP SMS as shown in the macOS Messages app (e.g. `GE-LIFE` for Great Eastern); used by `--otp-messages`
- `otpKeyword` — optional text the OTP SMS contains (case-insensitive), e.g. `one-time security code`. Only messages containing it are used. Needed when other messages share the sender — in Singapore, SMS from unregistered overseas senders such as Royal London all arrive as `Likely-SCAM`

## Running

Put the `download-quotes` script and `quotes.json` in `~/.perso/banktivity/`, then:

```bash
download-quotes
```

On each run the script checks GitHub for a newer release (needs `gh`): it downloads the new jar, removes the old one, updates itself and restarts. On the very first run it downloads the jar the same way. It then unlocks Bitwarden (the session is cached in `~/.bw_session`) and runs the jar with `--otp-messages`, so SMS OTP codes are read from the Messages app (see below) and only asked on the terminal if none arrives. Any extra arguments are passed through to the jar.

Providers run sequentially. The output Excel file is written to `~/Downloads/quotes.xlsx`.

### Options

```
--json=<file>       Config file (mandatory; the script passes quotes.json next to it)
--output=<dir>      Output directory (default: ~/Downloads)
--screenshots=<dir> Where to save a screenshot when a provider fails (default: ~/Downloads)
--headed            Show browser windows (useful for debugging, or if OCBC blocks headless again)
--browser=<name>    firefox or safari instead of Chrome
--otp-file          Read OTP codes from files instead of stdin:
                      Great Eastern → /tmp/ge-otp.txt
                      Royal London  → /tmp/rl-otp.txt
--otp-messages      Read SMS OTP codes from the macOS Messages app (see below),
                    falling back to stdin (or --otp-file) if none arrives.
                    Always passed by the download-quotes script
```

### Reading SMS OTP codes from Messages

With `--otp-messages` (on by default through `download-quotes`), Great Eastern and Royal London codes are read automatically from the Messages database (`~/Library/Messages/chat.db`) instead of being typed in. Requirements:

- **Text Message Forwarding** enabled on the iPhone for this Mac (Settings → Apps → Messages → Text Message Forwarding), so SMS show up in Messages on the Mac
- **Full Disk Access** for the app that launches `download-quotes` (System Settings → Privacy & Security → Full Disk Access → Terminal, iTerm, …). If launched from launchd, grant it to the `java` binary instead
- `otpSender` set on the provider in `quotes.json` — the sender name exactly as shown in Messages

When the OTP is requested, the newest unused message from `otpSender` (containing `otpKeyword`, if set) received in the last 2 minutes is searched for a 6-digit code (the SMS often arrives before the OTP page is detected). Messages is polled every 2 seconds for up to 3 minutes; if no code is found, the code is asked on the terminal (or read from the `--otp-file` file) as usual. Providers without `otpSender` always use the terminal/file, and so does every provider when the Messages database can't be read (no Full Disk Access) — a warning says so and there is no wait.

The database is opened read-only, only messages from `otpSender` are queried, and message text is never logged. Recent macOS versions often store the message body only in the `attributedBody` blob — it is decoded when the `text` column is empty.

### OCBC and bot protection

OCBC's Akamai bot protection answers the `HeadlessChrome` user-agent and automated browsers with an "Access Denied" page. With Chrome, OCBC runs headless with the automation markers hidden (`navigator.webdriver`, the "controlled by automated test software" switch) and a regular Chrome user-agent built from the installed Chrome's major version (read via `Google Chrome --version`). If that version can't be read, or with Firefox, OCBC falls back to a visible window. If OCBC starts blocking the headless browser again, run with `--headed`.

## Excel output

`quotes.xlsx` contains one sheet per calendar month (`yyyy-MM`), never pruned. Each daily run inserts a new block of rows **at the top** so the latest data is always visible first:

| Date | Provider | Fund Name | Ticker | Price | Currency |
|---|---|---|---|---|---|
| 2026-05-11 | yahoo | DBS Group Holdings | D05.SI | 39.10 | SGD |
| 2026-05-11 | yahoo | OCBC Bank | O39.SI | 15.50 | SGD |
| 2026-05-11 | great eastern | GreatLink Multi-Sector Income | GEV001 | 0.8901 | SGD |
| 2026-05-01 | yahoo | DBS Group Holdings | D05.SI | 38.50 | SGD |
| 2026-05-01 | great eastern | GreatLink Multi-Sector Income | GEV001 | 0.8750 | SGD |

Visual structure within each sheet:

- **Provider column** — consecutive rows sharing the same provider are merged into one cell, centred and highlighted in light blue
- **Provider separator** — a thin horizontal line between provider groups within the same day
- **Day separator** — a medium horizontal line between each day's block and the one below it
- **Price colour** — green background when the price is up vs the previous day, red when down; on the first run of a new month the previous month's sheet is used for comparison so colours are never lost at month boundaries
- **Autofilter** on all columns — slice by provider, fund, or date range directly in Excel

Each new month's sheet is created as the **leftmost tab** so the current month is always immediately visible. Running multiple times on the same day **updates** the existing rows rather than adding duplicates. Funds added or removed from the config simply appear or stop appearing in future runs.

## Building from source

```bash
./gradlew bootJar
```

The jar is produced at `build/libs/quote-downloader-*.jar`. Run the tests with `./gradlew test`; `./gradlew build` also installs a pre-commit hook that formats the code with Spotless (Google Java Format).

Releases use the Gradle release plugin: `./gradlew release -Prelease.useAutomaticVersion=true` tags the version and pushes it, and the `release` GitHub Actions workflow publishes the jar and the `download-quotes` script as release assets, where `download-quotes` picks them up.
