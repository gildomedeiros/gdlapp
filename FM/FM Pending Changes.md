# FM change list

## Pending

- Field-check 0.1.174 on the phone, mount and camera. Compare tap-distance and speed starts, lead at takeoff, burst continuity and ride end.

## FM 0.1.174 · Built 30 December 2026

[Signed debug APK](FM-0.1.174-debug.apk) · [Design and JSON settings](FM-Design.html#ltf-174) · [Interactive simulator](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#NS02) · [Wave ride logic](LTF%20Wave%20Ride%20Logic.html#lifecycle)

### What changed

Live LTF now chooses tap and speed rules from the selected ride mode. Five mirrored CW/ACW pairs have independent settings in `FM-settings.json`. Edit them before starting LTF. The two existing opposite-mode speed switches have moved out of the FM Settings screen. Existing values are retained. Missing keys take the defaults below.

| Group | S05 pair | JSON tap rule key | Tap default | Range default | Any direction |
| --- | --- | --- | --- | --- | --- |
| GRP1 · Opposite HS | 03 / 04 | `LTF opposite HS tap rule` | M5 | R1 | 1 |
| GRP1 · Opposite GOTOF | 09 / 10 | `LTF opposite GOTOF tap rule` | M5 | R1 | 1 |
| GRP2 · Same HS | 01 / 02 | `LTF same HS tap rule` | X | R1 | 1 |
| GRP2 · Same GOTOF | 05 / 06 | `LTF same GOTOF tap rule` | X | R1 | 1 |
| GRP3 · Hold pan | 07 / 08 | `LTF Hold pan tap rule` | X | R1 | 1 |

- **S02 · Tap distance.** GRP1 offers M1–M5. M5 measures ACW from the most CW bearing since tap for CW → ACW, mirrored for ACW → CW. GRP2 and GRP3 offer S, M1–M4 and X. X defaults to `AUTO`, measuring CW from the most ACW bearing for CW before takeoff, mirrored for ACW. Choose `CW` or `ACW` to fix the reference side. M5 and X use GPS bearings independently of lead and camera aim.
- **Range.** R1 allows increasing, decreasing or unchanged distance from the pivot. R2 also requires a closer fix than the previous one. S retains the 0.1.173 maximum-range test and always requires R2. All modes use `LTF tap takeoff distance (m)`.
- **S03 · Speed.** Above `LTF wave ride speed threshold (km/h)`, any direction can start or renew a ride by default. A fast paddle-out can qualify. Set a pair to `0` to check the pre-takeoff side for opening and the ride side for renewal. Hold uses the pre-takeoff side for both. Speed takes priority. If it fails while armed, FM checks tap distance on the same fix. R1 and R2 only affect tap distance.
- **Analysis.** `LtfTapRules.java` and `LtfSpeedRules.java` evaluate the two paths separately. Session and decision logs identify the pair, tap rule, range, reference, speed setting and trigger. Recorded playback retains the previous rules.

### What stays the same

**Timing can change.** A different fix can open or renew the ride. This can move the start of ride framing and capture, or extend their duration. The initial Heltec tap still requests the picture burst immediately in SNAP ON GTI mode.

| Stage or feature | Behaviour retained from FM 0.1.173 |
| --- | --- |
| S00 · Intro and S01 · Normal tracking | Intro uses zero lead. S01 uses the configured pre-takeoff lead. Live lead and pan controls remain available. |
| S02 · Heltec tap | Request pan Stop and suspend GOTOF while armed. The tap burst and arming timers run independently. Expiry without takeoff returns to S01. |
| S04–S05 · Picture bursts | Takeoff starts a burst or continues the same shutter press. Ride end releases the shutter once all independent holds have expired. The optional burst-speed and aim-entry triggers keep their own rules. |
| Video | With `LTF start recording only at takeoff or tap = 1`, a tap or takeoff requests a clip. Takeoff continues an armed clip. Ride end or arming expiry without takeoff requests Stop. Continuous recording keeps its existing behaviour. |
| Ride lead and Hold pan | The post-takeoff lead switch applies independently in the ride direction. Hold pan keeps a fixed heading and ignores lead. |
| GOTOF | A tap-distance takeoff with positive pre-lead can hold the heading between the original tap and camera aim lines. Frozen-area resets, lead preservation and release conditions stay the same. A speed takeoff while armed skips this hold. |
| HS | Tap-distance starts and restarts use range. A speed start, including one while armed, uses the first-speed setting. Zero selects range-based speed. Kickoff and motor stop rules remain in force. |
| Ride end and S06 | The ride deadline and early slowdown cancellation rules remain in force. S06 uses zero lead until timeout, a new tap or a speed takeoff. S01 restores the pre-takeoff lead. |
| Tilt and zoom | Tilt control and the separate opposite-direction zoom timer retain their own rules. |

**Verification.** All 461 automated tests passed, including ten new takeoff tests. The debug APK uses the same signing certificate as 0.1.173. Hardware checks remain pending.

## FM 0.1.173 · Built 29 December 2026

- [Signed debug APK](FM-0.1.173-debug.apk) · [Design](FM-Design.html#ltf-173) · [HS pan rules](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#RIDE-RATE) · [Wave ride logic](LTF%20Wave%20Ride%20Logic.html#PAN-08) · [LTF Report](LTF%20Report.html)
- [x] **S05-01 to S05-04 · First HS pan speed.** Set `LTF first HS pan speed on speed takeoff (× sidereal)` to `0` to use the same range calculation as tap-distance starts and restarts. Values from 128 through 800 select a fixed rate. The default remains 800. A speed takeoff while armed still counts as a speed takeoff. The start checks, direction, kickoff and ride window are unchanged.
- [x] **Settings and logs.** Added a settings hint and validation. Session headers record the configured mode. Each HS start records the effective mode, range, multiplier and command rate. LTF Report displays the range-based choice and the actual requested rate separately.
- All 451 unit tests passed. Tests covered both directions, same and opposite HS, with and without a tap, matching motor periods, changed range at restart and settings round trips. The APK signing certificate matches FM 0.1.172. Checked the report with a section of a 28 December D-Bah log and simulated entries for both modes. No physical mount, camera or phone test.

## FM 0.1.172 · Built 28 December 2026

- [Signed debug APK](FM-0.1.172-debug.apk) · [Design](FM-Design.html#ltf-172) · [Movement diagrams](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#takeoff-directions) · [Wave ride rules](LTF%20Wave%20Ride%20Logic.html#lifecycle)
- [x] **S03 and S05 · Opposite pan modes.** Added independent settings `LTF opposite GOTOF takeoff any direction` and `LTF opposite HS takeoff any direction`. Both default to `1`. Usable GPS motion strictly above the ride threshold in any direction opens or renews a ride. Set either to `0` to restore its directional checks. Same-direction and Hold pan modes keep their original rules.
- [x] **Logs and KML.** Record the effective speed rule, selected side, movement and ride decision. A qualifying fix can also refresh the separate zoom window.
- All 447 unit tests passed. The APK signing certificate matches FM 0.1.171. No physical mount, camera or phone test.
- Offline replay of both 27 December D-Bah runs (S05-09, 13,975 accepted fixes) reproduced all 66 original ride windows with directional checks. The new defaults opened 87 windows, including the same count of nine tap-distance openings. The first wave qualified 654 ms earlier at #4645. Paddle-out fixes #4323 and #4419 also opened rides. The window counts are software decisions, not a count of actual waves.

## FM 0.1.171 · Built 15 December 2026

- [Signed debug APK](FM-0.1.171-debug.apk) · [Design](FM-Design.html#ltf-171) · [LTF Report](LTF%20Report.html)
- All 441 automated tests passed. The APK signing certificate matches FM 0.1.170.
- LTF Report read 15 saved runs with and without simulated diagnostic fields. Both checks returned 19,529 raw records, 19,506 accepted fixes and 12 NOFIX records. The original logs were left intact.
- [x] **LOG-05 · Save LoRa signal and GPS quality in live LTF logs.** Each GPS `gpf_raw` entry records `rssi` (dBm), `snr` (dB), `satellites`, `hdop` and Loko Ground’s `missed` count, including fixes later rejected. `RAW,NOFIX` retains the packet number, sender time and available readings without adding a route point or refreshing position age. Tracking and capture rules are unchanged.

- [x] **UI-01 · Move Stop FM away from LTF.** The main screen ends with `LTG2 → Settings → Stop FM → Report`. LTF controls and the stop handler are unchanged.

## FM 0.1.170 · Built 15 December 2026

- [Signed debug APK](FM-0.1.170-debug.apk) · [Design](FM-Design.html#ltf-170) · [Stage flow](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#ltf-stage-flow)
- 435 automated tests passed. All 40 pan and lead combinations were checked against a simulated mount. The APK signing certificate matches FM 0.1.169.
- Nine saved runs reproduced all eight takeoff fixes and five early ends. Two rides used the normal deadline. One session stopped during the ride. Periodic anonymous receiver rows were treated as status in this offline comparison. See [recorded cases](LTF%20Wave%20Ride%20Logic.html#runs).
- The prepared file kept all 84 existing fields and added the four stage settings. All 88 fields passed the save and reload check.
- [ ] Field check on the phone, GTi and camera. Confirm the real shutter and video timing on a wave.


## 0.1.170 · Standardise setting names

- [x] Use the current screen labels below as the settings names in FM 0.1.170. Update the sample settings file, settings order, validation messages, design documentation and LTF reference pages together.

| ID | FM 0.1.169 JSON key | FM 0.1.170 shared name |
| --- | --- | --- |
| SET-01 | `LTF pan after takeoff` | `Pan after takeoff` |
| SET-02 | `LTF GOTOF opposite direction` | `GOTOF ride direction` |
| SET-03 | `LTF use lead` | `LTF enable lead before takeoff` |
| SET-04 | `LTF first HS pan speed (× sidereal)` | `LTF first HS pan speed on speed takeoff (× sidereal)` |
| SET-05 | `LTF HS restart speed (km/h at the surfer)` | `LTF range-based HS speed (km/h at the surfer)` |
| SET-06 | `LTF HS restart speed multiplier` | `LTF range-based HS speed multiplier` |
| SET-07 | `LTF burst hold (s)` | `LTF speed-triggered burst hold (s)` |
| SET-08 | `LTF tap HS start distance (m)` | `LTF tap takeoff distance (m)` |
| SET-09 | `tilt-disable` | `Disable tilt motor` |
| SET-10 | `Canon clip limit (minutes)` | `Video clip limit (minutes, 0 = continuous)` |

### Prepared settings and next-build checks

- [x] Prepare the supplied settings file outside FM. Renamed all ten keys and verified all 84 settings, including their values and types. The original contained no retired entries.
- [x] Read and write the ten new names directly. Assume the settings file already contains them. Skip automatic migration, old-key aliases and fallback reads for these ten renames.
- [x] Preserve saved values, data types, units and defaults. Keep all pan mode values and the GOTOF direction mapping (`"0"` = same, `"1"` = opposite). Preserve independent lead selections before and after takeoff, including OFF before and ON after.
- [x] Keep the 1.0 m tap takeoff default. Tap distance still applies to HS, GOTOF and Hold pan. Keep zero as continuous video. No change to aiming, capture or motor behaviour.
- [x] Test loading the prepared file, live edits where supported, save and reload. Check that all ten settings retain their values and types and that FM writes no duplicate or retired keys.

## 0.1.170 · LTF intro and Skip intro

- [x] **S00 · Intro.** Start live LTF with GOTOF centred on the surfer at 0 m lead. Keep the saved lead settings intact. Use the existing recording and burst controls. The intro adds no capture command or timer.
- [x] **S00 exit rules.** End the intro once, as soon as any one of the four conditions below occurs. Remove the zero-lead override and hide Skip intro for the rest of the run. Setting `LTF intro distance (m)` to 0 bypasses S00 at startup.

| ID | Exit condition | Next action |
| --- | --- | --- |
| S00-01 | Surfer reaches `LTF intro distance (m)` (default 50 m) from the initial surfer position. | Resume S01 normal tracking. |
| S00-02 | First accepted Heltec `SINGLE_TAP` or `DOUBLE_TAP`, even before the first GPS fix. | Enter S02 immediately. Process that same tap once for normal arming and capture. Radio retries do not count again. |
| S00-03 | First wave ride opens, including a qualifying speed takeoff without a tap. | Go directly through S04 to the selected S05 ride mode. Apply ride lead and capture rules immediately, even inside 50 m. |
| S00-04 | Operator presses **Skip intro**, even before the first GPS fix. | Resume S01 normal tracking. |

- [x] Measure straight-line ground distance in any direction from the first fresh, accepted surfer fix at or after LTF start. Keep the origin fixed through GOTOF corrections and GPS gaps. Ignore cumulative travel, distance from the mount and distance from its aim line.
- [x] If conditions coincide, honour the normal tap and takeoff sequence without an intervening S01 move or duplicate capture. Respect in-flight GTi commands. S01 uses the configured before-takeoff direction and lead, including OFF. Armed expiry, ride expiry and returning within 50 m all leave the intro finished.
- [x] Test all four exits. Check 30 m out and back without a tap or ride, 49.9 m, exactly 50 m, GPS gaps, skip before the first fix, a tap during NOFIX, six copies of one tap, speed takeoff inside 50 m and takeoff on the distance-crossing fix. Verify lead ON and OFF, uninterrupted capture and a fresh intro on the next run.

## 0.1.170 · LTF ride behaviour

- [x] **End the ride early after a confirmed slowdown.** Once GPS ground speed exceeds the ride threshold (default 12 km/h) during this ride, end S05 after 2 continuous seconds below 4 km/h, regardless of direction. Keep normal expiry as the fallback. See [LTF Wave Ride Logic](LTF%20Wave%20Ride%20Logic.html#early) for the settings and GPS gap handling.
- [x] **S06 · Post-ride tracking.** After either ride end, use GOTOF at 0 m lead for `LTF post wave ride no lead duration (s)` (default 30). Expiry restores S01. A new tap cancels the timer and enters S02. A qualifying speed takeoff cancels it and goes through S03 → S04 → S05. Zero skips S06. See [S06-01 to S06-06](FM-Design.html#ltf-post-ride).

## 0.1.170 · LTF stage logging

- [x] **LOG-01 · Record the full sequence in every LTF JSONL log.** Use the exact [flow diagram](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#ltf-stage-flow) IDs for S00 intro, S01 normal tracking, S02 tap armed, S03 speed check, S04 takeoff, S05 ride and S06 post-ride. Log the starting stage, each transition and the final stage at session end. Preserve the order of steps that happen on the same fix, including S03 and S04. Identify skipped stages explicitly without recording a false entry.
- [x] **LOG-02 · Explain each decision.** Include timestamp, elapsed session time, previous and next stage, rule ID, reason, ride ID and the relevant GPS fix ID or Heltec event identity when available. Record the actual value and threshold for distance, speed and timer decisions. Include timer starts, resets, cancellations and expiry. Log taps during NOFIX without inventing a fix. Flag retries without duplicating a transition.
- [x] **LOG-03 · Trace actions back to the stage.** Tag fix decisions, pan and capture requests and GTi confirmations with the stage and applicable branch or rule ID. Include S00-01 through S00-04, S05-01 through S05-10, S06-01 through S06-06 and GOTOF F01 through F08 when applicable. Record effective pan mode, direction and lead. Keep requests linked to their confirmations even if the stage changes in between.
- [x] **LOG-04 · Verify from the log alone.** Reconstruct a tap ride, a speed-only ride, an armed timeout, both ride endings and every S06 exit or bypass. Check that a tap during S06 immediately enters S02, six copies count once, and armed timeout then returns to S01. Verify timestamps, fix IDs and the selected ride branch without relying on screen notes.
