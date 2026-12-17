# VT 4.0.10 — Loko tap positioning

Version code 33. Tap gestures change the drone’s filming position during a Diagonal tracking session. The heading offset and gimbal bands retain their existing meanings.

## Configure the step

In `vt_settings.json`, set `"positioningAngleStepDegrees": 10`. VT accepts a number from 0.1 to 80 degrees. A missing field defaults to 10. Start loads the step and the initial `positioningAngleDegrees`. A tap changes only the live session. New folders use Diagonal mode. Existing configuration files keep their saved mode and values.

## Timing and direction

Looking out to sea, increasing the angle moves the target right. Decreasing it moves the target left. Zero points towards the beach.

| Input | Decision | Example from +35° with a 10° step |
|---|---|---|
| One single | After 2 seconds, add one step | +45° |
| Two distinct singles up to 2 seconds apart | Subtract one step when the second arrives | +25° |
| One native double | Subtract one step immediately, discarding any pending single | +25° |

VT uses local receipt times. Repeated radio copies with the same device, boot and event number count once. Pairing requires the same device and boot. A third single opens a fresh window. The control loop makes the decision on its next eligible cycle.

## Route handling

- The first gesture uses the live drone angle around the surfer. Keep the current route while a single awaits confirmation. Further gestures during a tap move adjust the last requested target. After arrival, use the actual angle again.
- Limit the target to −80° through +80°. A confirmed tap can replace an ordinary frozen route even when the numerical angle matches. Repeated requests past an already selected limit leave the route alone.
- Use the normal checks for distance, tolerance, path clearance, boundary and excursion. A step inside the tolerance can change the target without starting travel.
- A ride cancels ordinary positioning and any unconfirmed single. VT keeps the last confirmed angle. After the ride and any retreat cooldown, the planner reassesses the live positions.
- Taps during setup, aiming only, rides, retreat, cooldown, return, pauses, movement timeout or Stop cannot request travel. A loss of GPS or a disconnect clears a pending single.

## Verification and diagnosis

`lora_tap` records a distinct received gesture. `tap_positioning` records the decision, its reason, the actual and base angles, old and new targets and whether an existing route was cancelled. Join the session and cycle to `movement_cycle` and the command submission log to check the outcome.

The desktop tests use real wire records with a simulated aircraft port. The build was verified offline. Aircraft response and end-to-end radio timing remain unverified in flight.
