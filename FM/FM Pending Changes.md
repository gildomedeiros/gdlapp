# FM change list

## Pending

### Next build · LTF takeoff settings

- [ ] **Configure five pairs in `FM-settings.json`.** Each CW/ACW pair shares a tap rule, a range rule and a speed direction setting. Configure the five pairs independently before starting LTF. Keep these rules out of the FM UI, including the two GRP1 speed controls currently in Settings. Keep live pan and lead controls. The [HTML simulator](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#NS02) remains interactive.

| Group | NS05 pair | Proposed JSON tap rule key | Tap default | Range default | Any direction |
| --- | --- | --- | --- | --- | --- |
| GRP1 · Opposite HS | 03 / 04 | `LTF opposite HS tap rule` | M5 | R1 | 1 |
| GRP1 · Opposite GOTOF | 09 / 10 | `LTF opposite GOTOF tap rule` | M5 | R1 | 1 |
| GRP2 · Same HS | 01 / 02 | `LTF same HS tap rule` | X | R1 | 1 |
| GRP2 · Same GOTOF | 05 / 06 | `LTF same GOTOF tap rule` | X | R1 | 1 |
| GRP3 · Hold pan | 07 / 08 | `LTF Hold pan tap rule` | X | R1 | 1 |

**Default behaviour.** S03 checks speed first. Above `LTF wave ride speed threshold (km/h)`, a qualifying fix can open a ride before a turn or tap-distance threshold is reached. R1 and R2 apply only to tap distance. If speed does not qualify while armed, check tap distance on the same fix. The selected ride pan stays unchanged.

### Implementation and verification

- [x] **S03 · Opposite mode speed defaults in the simulator.** Keep both `LTF opposite GOTOF takeoff any direction` and `LTF opposite HS takeoff any direction` at the existing default of `1`. The simulator shows both settings together for GRP1 and highlights the active one. They work independently. Speed must exceed the threshold. At 0 the pre-takeoff direction starts a ride and the ride direction renews it. At 1 either operation accepts any direction. A failed speed check leaves the armed tap test eligible on the same fix. [Compare marked GPS steps in the proposed simulator](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#NS02).

- [ ] **S03 · Extract speed decisions from `Gpf.java` into `LtfSpeedRules.java`.** Evaluate GPS step eligibility, speed strictly above the threshold, direction from consecutive bearings and the selected pair’s any-direction setting. Use the pre-takeoff side for opening and the ride side for renewal when directional checks apply.
  - Return `IGNORE`, `OPEN_RIDE` or `RENEW_RIDE`. On `IGNORE`, an armed tap can still qualify on the same fix. On `OPEN_RIDE`, speed wins and the fix opens the ride once.
  - Keep both rule modules independent. `Gpf.java` coordinates the checks, updates the ride window and preserves the separate pan and zoom timers. `LtfStages.java` keeps early ride cancellation. R1 and R2 apply only to tap distance.
  - **Tests.** Check opening and renewal across all ten modes with each speed setting at `0` and `1`. Include CW, ACW, straight in and out, threshold equality, a previous fix inside minimum range and simultaneous speed and tap-distance triggers.

- [ ] **S03 · Extend any-direction speed settings to GRP2 and GRP3 in FM.** The proposed simulator now includes these controls. Default each to `1` for speed takeoff and ride renewal above `LTF wave ride speed threshold (km/h)`. At `0`, both checks require the selected pre-takeoff direction in these groups. Keep the tap-distance fallback and ride pan unchanged.
  - [GRP2 · Same direction](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#GRP2-NS02-X) uses independent `LTF same GOTOF takeoff any direction` and `LTF same HS takeoff any direction` settings.
  - [GRP3 · Hold pan](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#GRP3-NS02-X) uses one `LTF Hold pan takeoff any direction` setting for both CW and ACW. Keep the camera heading fixed throughout the ride.

- [ ] **S02 · Make the [E-card tap-distance rules](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#tap-takeoff-diagrams) modular by S05 ride selection.** Extract the decision from `Gpf.evaluateArmedFix()` into `LtfTapRules.java`. Return `WAIT`, `UPDATE_REFERENCE` or `TAKEOFF`.
  - **Proposed groups.** Use the [NS02 simulator](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#NS02) and [grouped NS05 table](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#NS05) for the next design. Keep the existing S05 numbers from `AimOptions.branch()` for comparison. These defaults are pending implementation.
  - **Ride mode changes.** When the user switches ride modes, apply the saved settings for the selected pair. For X, use the saved reference choice for that pair.
  - **GRP1 · Opposite direction.** GRP1-NS05-03, GRP1-NS05-04, GRP1-NS05-09 and GRP1-NS05-10 offer M1–M5. Default to **GRP1-NS02-M5 · Automatic turning point**. CW → ACW tracks the most CW fix since tap and measures ACW from that bearing. ACW → CW mirrors this. The selected directions determine the turning point automatically.
  - **GRP2 · Same direction.** GRP2-NS05-01, GRP2-NS05-02, GRP2-NS05-05 and GRP2-NS05-06 offer GRP2-NS02-S, GRP2-NS02-M and **GRP2-NS02-X · Most CW or ACW position** (default). Ride pan uses the selected HS or GOTOF direction.
  - **GRP3 · Hold pan.** GRP3-NS05-07 and GRP3-NS05-08 share the GRP2 tap-distance tests. Offer GRP3-NS02-S, GRP3-NS02-M and **GRP3-NS02-X · Most CW or ACW position** (default). Hold the heading throughout the ride. S03 handles speed takeoff independently for all groups.
  - **Shared tests.** S preserves the current maximum-range GPS reference and requires a closer fix. M offers M1–M4 in GRP2 and GRP3. X lets the user choose the most CW or ACW bearing since tap. Initially measure CW from the most ACW fix for CW before takeoff, mirrored for ACW. M and X default to R1 (any range change), with R2 (closer than the previous fix) selectable. Keep `LTF tap takeoff distance (m)` for all ten modes.
  - **Shared measurements.** Keep the original tap fix separate from the running reference. Compute ranges, bearings and signed sideways distances from the physical pivot. M5 and X use the bearing of the saved fix independently of camera aim and lead.
  - Keep S03 speed priority, arming, reference resets, logging, ride timing, pan and capture outside the tap rule module. Log the selected pair and effective tap, range, reference and speed settings for replay.
  - **Tests.** Cover all ten modes, both directions, threshold equality, range changes and simultaneous speed and distance triggers. Compare S against FM 0.1.173. Verify that GRP2 and GRP3 make the same takeoff decision for identical settings and paths. Verify that an M5 reference updates until the turn and stops updating at takeoff.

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
