# Parallel providers: design

**Why:** a run takes the sum of all sites' times. Scraping the sites at the same time makes it
about as long as the slowest one.

**History:** `13b0a34` made the run sequential because OTP prompts were buried in log output. SMS
codes are now read from Messages, so nobody has to type them in the normal case.

## Design

- One thread and one browser per enabled provider. A failing provider doesn't stop the others.
- Symbol check and Bitwarden stay before the scraping; the Banktivity write stays after it, once,
  with quotes in `quotes.json` order.
- Each provider watches Messages for its own SMS independently (sender + keyword tell them apart).
  A lock around the wait would make the second provider miss an SMS older than the 2 min lookback.
  A message is never used twice, also across threads.
- Codes typed in the terminal are still asked one at a time.
- Threads are named after their provider, so each log line shows it.
- `--sequential` runs one provider at a time. Automatic with Safari (one automated session only).
- Ctrl-C closes every open browser and writes nothing to Banktivity.

**Non-goal:** holding back log lines during a terminal OTP prompt. It is a rare fallback;
`--sequential` covers it.

## Approaches

1. **All providers in parallel (chosen).** Fastest.
2. Only the providers without SMS in parallel: simpler, but the SMS ones still queue.
3. One browser with several tabs: a WebDriver isn't thread-safe, and OCBC needs its own options.
