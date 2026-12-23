# Tests

Plain-JVM tests for the app's pure logic. No emulator, no Android SDK, no
JUnit (the project has no test dependency): a small `check()` harness in
`android/app/src/test/jvm/tests/MainTest.kt`, run by a `main()` that exits
non-zero if anything fails.

## Run

```sh
android/app/src/test/jvm/run-tests.sh
```

Needs a JDK 17+ and `kotlinc`. By default the script looks in
`~/workspace/toolchain/jdk21` and `~/workspace/toolchain/kotlinc`; override
with `JAVA_HOME` / `KOTLINC`:

```sh
JAVA_HOME=/path/to/jdk KOTLINC=/path/to/kotlinc android/app/src/test/jvm/run-tests.sh
```

Output ends with `N checks, 0 failures` / `ALL TESTS PASSED`, or lists the
failed checks and exits 1.

## How it works

The script compiles these app files against the minimal stubs in
`android/app/src/test/jvm/stubs/` (in-memory `SharedPreferences`, a small
real JSON parser for `org.json`, and just enough Android view/sensor surface
for `Qibla.kt` to compile):

- `PersianDate.kt`, `NearCity.kt`, `Occasions.kt` — Jalali conversion, leap
  years, round trips, Hijri shift, occasion dates, offline nearest city.
- `Prayer.kt`, `Qibla.kt` — prayer times for Tehran/Karaj/Mashhad (order,
  plausible hours, Mashhad earlier than Tehran), qibla bearings for
  Tehran/Karaj/Mashhad/London/New York.
- `Rate.kt` — price-table parsing from a real-format channel post (Persian
  digits, thousand separators, thousand-Toman coin/mazneh scaling, Rial
  lines), newest-post-only parsing (a partial newest post does not inherit
  the older post's euro/coin lines), malformed-separator and range/jump
  guards, TGJU Rial/Toman handling, incomplete-table cache protection,
  calendar-day chart series with gaps, stale-cache seeding guard, failure
  backoff, percent sanity.
- `Weather.kt` — cache coordinates (old city's weather hidden after a city
  change), unknown high/low shown as nothing, failure backoff.
- `IpLookup.kt` — bidi/control stripping (ZWNJ preserved), country voting
  (strong foreign consensus vs the Iran rule), cache accessors.

`DetailDialogs.kt`, `LineChart.kt` and `UsageChart.kt` are Android UI and are
not compiled by the test script; they are covered by compiling the whole app.

The stubs live under `src/test/jvm/`, deliberately outside `src/test/java`,
so Gradle's unit-test source set never picks them up. If JUnit is added to
the project later, `MainTest.kt` checks translate one-to-one into `@Test`
methods.
