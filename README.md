# quote-downloader

A headless browser scraper that fetches daily investment fund prices from multiple financial portals and writes them into [Banktivity](https://www.banktivity.com/)'s price history through [banktivity-cli](https://github.com/lolobored/banktivity-swift-mcp). Built for personal use.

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
- [banktivity-cli](https://github.com/lolobored/banktivity-swift-mcp), installed in `~/.local/bin` (or on the `PATH`) — writes the prices into Banktivity. `download-quotes` installs the latest build into `~/.local/bin` on every run, or keeps the current one if that fails

## Configuration

Create a `quotes.json` file (not committed — keep it private). See `quotes.json.sample` for the full structure:

```json
[
  {
    "name": "yahoo",
    "enabled": true,
    "funds": [
      { "fundId": "D05.SI", "fundName": "DBS Group Holdings", "currency": "SGD", "banktivitySymbol": "d05.si" }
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
        "currency": "SGD",
        "banktivitySymbol": "glmsif"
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
- `banktivitySymbol` — symbol of the fund's security in Banktivity (case-insensitive). Funds without one are scraped but not written to Banktivity. Checked against Banktivity at startup, before any login: an unknown symbol stops the run and the error lists Banktivity's symbols. A `currency` different from the security's is a warning
- `otpSender` — sender of the provider's OTP SMS as shown in the macOS Messages app (e.g. `GE-LIFE` for Great Eastern); used by `--otp-messages`
- `otpKeyword` — optional text the OTP SMS contains (case-insensitive), e.g. `one-time security code`. Only messages containing it are used. Needed when other messages share the sender — in Singapore, SMS from unregistered overseas senders such as Royal London all arrive as `Likely-SCAM`

## Running

Put the `download-quotes` script and `quotes.json` in `~/.perso/banktivity/`, then:

```bash
download-quotes
```

On each run the script checks GitHub for a newer release (needs `gh`): it downloads the new jar, removes the old one, updates itself and restarts. On the very first run it downloads the jar the same way. It then unlocks Bitwarden (the session is cached in `~/.bw_session`) and runs the jar with `--otp-messages`, so SMS OTP codes are read from the Messages app (see below) and only asked on the terminal if none arrives. Any extra arguments are passed through to the jar.

Providers run in parallel, each in its own browser, so a run takes about as long as the slowest site. Log lines show the provider in brackets. The OCBC push notification and the SMS codes can therefore arrive around the same time. If a code has to be typed in, providers ask for it one at a time. Use `--sequential` to run one provider at a time. Ctrl-C closes the browsers and writes nothing to Banktivity.

Once every provider is done, the prices are written into Banktivity (see [Banktivity price sync](#banktivity-price-sync)).

### Options

```
--json=<file>       Config file (mandatory; the script passes quotes.json next to it)
--banktivity-cli=<path>   Path to banktivity-cli (default: ~/.local/bin/banktivity-cli
                          if it exists, otherwise banktivity-cli on the PATH)
--banktivity-vault=<path> Banktivity .bank8 vault (default: BANKTIVITY_FILE_PATH, or
                          the Banktivity 10 vault if there is exactly one)
--screenshots=<dir> Where to save a screenshot when a provider fails (default: ~/Downloads)
--headed            Show browser windows (useful for debugging, or if OCBC blocks headless again)
--browser=<name>    firefox or safari instead of Chrome
--sequential        Run providers one at a time instead of in parallel (always the case
                    with Safari, which allows only one automated session)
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

When the OTP is requested, the newest unused message from `otpSender` (containing `otpKeyword`, if set) received in the last 2 minutes is searched, by each provider independently, for a 6-digit code (the SMS often arrives before the OTP page is detected). Messages is polled every 2 seconds for up to 3 minutes; if no code is found, the code is asked on the terminal (or read from the `--otp-file` file) as usual. Providers without `otpSender` always use the terminal/file, and so does every provider when the Messages database can't be read (no Full Disk Access) — a warning says so and there is no wait.

The database is opened read-only, only messages from `otpSender` are queried, and message text is never logged. Recent macOS versions often store the message body only in the `attributedBody` blob — it is decoded when the `text` column is empty.

### OCBC and bot protection

OCBC's Akamai bot protection answers the `HeadlessChrome` user-agent and automated browsers with an "Access Denied" page. With Chrome, OCBC runs headless with the automation markers hidden (`navigator.webdriver`, the "controlled by automated test software" switch) and a regular Chrome user-agent built from the installed Chrome's major version (read via `Google Chrome --version`). If that version can't be read, or with Firefox, OCBC falls back to a visible window. If OCBC starts blocking the headless browser again, run with `--headed`.

## Banktivity price sync

After scraping, each price that changed is added to the price history of its fund's Banktivity security (`banktivitySymbol`), dated the day of the run — one `banktivity-cli securities import-prices` call per security.

- **Unchanged prices are not written.** A price equal to the security's latest one in Banktivity, on or before its date, is left out, so weekends and holidays add no entries; a day without an entry means the price was the same, or there was no run. When nothing changed, Banktivity doesn't need to be closed. If the latest price can't be read, the price is written anyway.
- **The last run of the day wins.** If Banktivity already has a different price for the date, it is replaced (`--update-existing`); an identical one is left alone. This also replaces a price typed by hand for that day. Other days are not touched, except those of prices still pending from an earlier run. Needs a `banktivity-cli` with `import-prices --update-existing`, which `download-quotes` installs; with an older one the prices stay pending.
- **Banktivity must be closed** for the write — the CLI refuses otherwise, to avoid corrupting the vault. If it is open, the run asks: `Banktivity is open — quit it and press Enter to sync prices, or type s to skip:`. Press Enter once Banktivity is closed to retry.
- **Nothing is lost.** Prices that can't be written — skipped, Banktivity still open with no terminal to answer (e.g. under launchd), or a CLI error — are kept in `pending-prices.json` next to `quotes.json` and written first on the next run, even if every provider fails then. The file is deleted once empty; an unreadable one is moved to `pending-prices.json.corrupt`.

The run ends with a summary: prices imported, updated, unchanged, left pending, and funds without a `banktivitySymbol`.

Prices written this way go into the Mac's vault; check that Banktivity's sync carries them to your other devices.

## Building from source

```bash
./gradlew bootJar
```

The jar is produced at `build/libs/quote-downloader-*.jar`. Run the tests with `./gradlew test`; `./gradlew build` also installs a pre-commit hook that formats the code with Spotless (Google Java Format).

Releases use the Gradle release plugin: `./gradlew release -Prelease.useAutomaticVersion=true` tags the version and pushes it, and the `release` GitHub Actions workflow publishes the jar and the `download-quotes` script as release assets, where `download-quotes` picks them up.
