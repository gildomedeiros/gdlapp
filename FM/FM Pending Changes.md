# FM pending changes

## Next build · Standardise setting names

- [ ] Use the current screen labels below as the settings names in the next build. Update the sample settings file, settings order, validation messages, design documentation and LTF reference pages together.

| ID | FM 0.1.169 JSON key | Proposed shared name |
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
- [ ] Read and write the ten new names directly. Assume the settings file already contains them. Skip automatic migration, old-key aliases and fallback reads for these ten renames.
- [ ] Preserve saved values, data types, units and defaults. Keep all pan mode values and the GOTOF direction mapping (`"0"` = same, `"1"` = opposite). Preserve independent lead selections before and after takeoff, including OFF before and ON after.
- [ ] Keep the 1.0 m tap takeoff default. Tap distance still applies to HS, GOTOF and Hold pan. Keep zero as continuous video. No change to aiming, capture or motor behaviour.
- [ ] Test loading the prepared file, live edits where supported, save and reload. Check that all ten settings retain their values and types and that FM writes no duplicate or retired keys.

## Next build · LTF intro and Skip intro

- [ ] **S00 · Intro.** Start live LTF with GOTOF centred on the surfer at 0 m lead. Keep the saved lead settings intact. Use the existing recording and burst controls. The intro adds no capture command or timer.
- [ ] **S00 exit rules.** End the intro once, as soon as any one of the four conditions below occurs. Remove the zero-lead override and hide Skip intro for the rest of the run. Setting `LTF intro distance (m)` to 0 bypasses S00 at startup.

| ID | Exit condition | Next action |
| --- | --- | --- |
| S00-01 | Surfer reaches `LTF intro distance (m)` (default 50 m) from the initial surfer position. | Resume S01 normal tracking. |
| S00-02 | First accepted Heltec `SINGLE_TAP` or `DOUBLE_TAP`, even before the first GPS fix. | Enter S02 immediately. Process that same tap once for normal arming and capture. Radio retries do not count again. |
| S00-03 | First wave ride opens, including a qualifying speed takeoff without a tap. | Go directly through S04 to the selected S05 ride mode. Apply ride lead and capture rules immediately, even inside 50 m. |
| S00-04 | Operator presses **Skip intro**, even before the first GPS fix. | Resume S01 normal tracking. |

- [ ] Measure straight-line ground distance in any direction from the first fresh, accepted surfer fix at or after LTF start. Keep the origin fixed through GOTOF corrections and GPS gaps. Ignore cumulative travel, distance from the mount and distance from its aim line.
- [ ] If conditions coincide, honour the normal tap and takeoff sequence without an intervening S01 move or duplicate capture. Respect in-flight GTi commands. S01 uses the configured before-takeoff direction and lead, including OFF. Armed expiry, ride expiry and returning within 50 m all leave the intro finished.
- [ ] Test all four exits. Check 30 m out and back without a tap or ride, 49.9 m, exactly 50 m, GPS gaps, skip before the first fix, a tap during NOFIX, six copies of one tap, speed takeoff inside 50 m and takeoff on the distance-crossing fix. Verify lead ON and OFF, uninterrupted capture and a fresh intro on the next run.

## LTF · Proposed ride behaviour

- [ ] **End the ride early after a confirmed slowdown.** Once GPS ground speed exceeds the ride threshold (default 12 km/h) during this ride, end S05 after 2 continuous seconds below 4 km/h, regardless of direction. Keep normal expiry as the fallback. See [LTF Wave Ride Logic](LTF%20Wave%20Ride%20Logic.html#early) for the proposed settings and GPS gap handling.
- [ ] **S06 · Post-ride tracking.** After either ride end, use GOTOF at 0 m lead for `LTF post wave ride no lead duration (s)` (default 30). Expiry restores S01. A new tap cancels the timer and enters S02. A qualifying speed takeoff cancels it and goes through S03 → S04 → S05. Zero skips S06. See [S06-01 to S06-06](FM-Design.html#ltf-post-ride).

## Next build · LTF stage logging

- [ ] **LOG-01 · Record the full sequence in every LTF JSONL log.** Use the exact [flow diagram](LTF%20SNAP%20ON%20GTI%20-%20Proposed%20Logic.html#ltf-stage-flow) IDs for S00 intro, S01 normal tracking, S02 tap armed, S03 speed check, S04 takeoff, S05 ride and S06 post-ride. Log the starting stage, each transition and the final stage at session end. Preserve the order of steps that happen on the same fix, including S03 and S04. Identify skipped stages explicitly without recording a false entry.
- [ ] **LOG-02 · Explain each decision.** Include timestamp, elapsed session time, previous and next stage, rule ID, reason, ride ID and the relevant GPS fix ID or Heltec event identity when available. Record the actual value and threshold for distance, speed and timer decisions. Include timer starts, resets, cancellations and expiry. Log taps during NOFIX without inventing a fix. Flag retries without duplicating a transition.
- [ ] **LOG-03 · Trace actions back to the stage.** Tag fix decisions, pan and capture requests and GTi confirmations with the stage and applicable branch or rule ID. Include S00-01 through S00-04, S05-01 through S05-10, S06-01 through S06-06 and GOTOF F01 through F08 when applicable. Record effective pan mode, direction and lead. Keep requests linked to their confirmations even if the stage changes in between.
- [ ] **LOG-04 · Verify from the log alone.** Reconstruct a tap ride, a speed-only ride, an armed timeout, both ride endings and every S06 exit or bypass. Check that a tap during S06 immediately enters S02, six copies count once, and armed timeout then returns to S01. Verify timestamps, fix IDs and the selected ride branch without relying on screen notes.
