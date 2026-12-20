# VT 4.0.11 — Loko tap positioning

Version code 34. The changes apply to Loko gestures in Diagonal mode. See [E01 in the behaviour guide](../VT%20Behaviour.html#E01) for the stage flow and examples.

## Settings

VT reads these optional numeric fields from `vt_settings.json` at Start. It leaves existing files alone.

| Key | Default if missing | Range | Effect |
|---|---:|---:|---|
| `positioningAngleStepDegrees` | 15 | 0.1–80 | Degrees per gesture. An existing 10 still gives a 10° step. |
| `tapArrivalSpeedPerMetre` | 0.3 | 0.05–0.4 | Requested m/s per metre left to the next waypoint or goal on a tap route. |

At 5 m remaining, the tap default requests 1.5 m/s. Ordinary positioning and return still request 1 m/s at that distance. The speed cap, 1 m arrival tolerance, waypoint checks and original movement deadline still apply.

## Decisions

VT captures the actual angle around the surfer from the gesture’s GPS fix and the aircraft position available on the control tick. The active route continues during the two-second recognition window. A single adds one step. Two singles within that window subtract one step from the first angle. A native double acts immediately and supersedes any pending single. The target stays within ±80°.

When the gesture resolves, VT checks the latest positions. At or inside the approach threshold, VT can accept the angle and hold if the error is within tolerance. Otherwise it checks the whole candidate route before replacing the current one.

For example, with 31 m retreat, 2 m planning allowance, 36 m filming distance and a 5 m reapproach margin, the decisions are as follows.

| Separation | Decision when travel is needed |
|---|---|
| Below 31 m | Retreat has priority. |
| 31 m to under 33 m | Validate an outward escape and all remaining legs to the requested angle at 36 m. |
| 33 m through 41 m | Keep the live radius and check the direct path or detour. |
| Above 41 m | Plan to the requested angle at 36 m. |

These distances follow the selected settings. New folders still use 28 m filming distance and 23 m retreat. With retreat disabled there is no retreat clearance gap.

If the destination, boundary, clearance, escape or excursion checks fail, VT discards the tap. It keeps the previous valid target and route without scheduling a retry. A later gesture starts from a fresh actual angle. Ride, retreat, cooldown, return, control and GPS checks still take priority. Live changes can interrupt an accepted move.

## Verification

In `tap_positioning`, compare `actualAngleDegrees`, `previousTargetDegrees`, `requestedTargetDegrees`, `requestedRadiusMetres` and `newTargetDegrees`. Check `status`, `reason` and `routeDecision`. A blocked tap with a retained route keeps its journey ID. Use `movement_cycle` to check the active speed coefficient and `journey_outcome` for arrival or interruption.

Run `tools/test-aiming.ps1` for deterministic controller and command tests. The simulations assume ideal velocity response. They do not verify physical braking or overshoot.
