# Front sensor, button lights, modes and timeouts

How the Lenovo CD-3L501F's hand sensor, button lights and sleep state fit together, as Lenovo's own app (`com.walnut.bluetooth`) does it, and where FrameRevive matches or differs. Read from the app's disassembly (apktool, smali; class names are obfuscated) and checked on a frame on 2026-12-06. Items marked "not observed" come from reading code only.

To reproduce: `adb pull /system/priv-app/Walnut-device/Walnut-device.apk`, then `apktool d -r`. The pieces are in `b/f/j/a` (gestures), `b/f/k/a` (key presses), `b/f/w/J` (sensor mode), `b/f/w/w` and `b/f/w/v` (lights), `b/f/s/b/*` (proximity), `com/smart_frame/AndroidApplication` (wires them together) and `b/f/v/*` (sleep states).

## The parts, as the app sees them

- **Gesture keys.** An input device named `gesture` sends key codes 289..292 for a wave. The app acts on the key UP.
- **Front buttons.** An input device named `as9061d_key` sends Plus (24), Minus (25) and Star (295).
- **Button lights.** The `led` system service: `LedOn(percent)` and `LedOff()`, called by reflection.
- **Sensor mode.** The `tsensor` system service: `TSensorGSOn()` (gesture mode) and `TSensorPSOn()` (proximity mode), called by reflection. No arguments, no authentication in the app. FrameRevive can call both without any permission (tested 2026-12-06).
- **Proximity reading.** The standard Android proximity sensor (type 8). It only produces readings while the chip is in proximity mode. The app reads `values[0]` and treats above 0 as a hand, anything else as no hand. There are no distance thresholds and no smoothing. The raw log line `Proximity: distance = 1` or `= 2` comes from the sensor HAL; 2 became 1.0 (hand) and 1 became 0.0 (nothing).
- **Sleep state.** Eight states (`SLEEP_ON`, `SLEEP_OFF`, and each with `_TIME_`, `_PHONE_` or `_VOICE_TRIGGERED`). The three `SLEEP_ON_*_TRIGGERED` states count as "sleeping" for the proximity rule below.

## Two modes of the sensor chip

| Mode | What the chip reports | Entered by |
|---|---|---|
| Gesture (GS) | Waves, as key events 289..292. No proximity readings. | App start; a hand seen in proximity mode (when not sleeping) |
| Proximity (PS) | Hand near or not, as proximity readings. No waves. | 60 s idle; entering sleep |

## Switching rules (Lenovo)

1. **App start:** lights to 100 %, then gesture mode.
2. **Idle:** 60 s (0xea60 ms) after the last activity, switch to proximity mode.
3. **Hand seen in proximity mode:** if the reading is above 0 and the frame is not in a `SLEEP_ON_*` state, switch to gesture mode. That approach produces no wave, so it cannot flip the photo.
4. **Entering sleep** (screen reported "off", device status "sleepmode"): switch to proximity mode.
5. **Waking:** the app reports screen "on" and device status "active". It does not call either mode switch, so the chip stays in whatever mode it was in (proximity, after rule 4) until a hand is seen (rule 3). Not observed on hardware.
6. **A hand while sleeping:** ignored for mode purposes (rule 3 requires not sleeping).

What counts as activity (restarts the 60 s timer, and entering gesture mode restarts it too):
- every gesture key up, including one rejected by the cooldown or by the "gestures on" setting (the timer is restarted before those checks);
- every key up of Plus, Minus and Star.

Touches on the screen are not counted by the original. Idle timer messages are not cancelled by sleep; they are harmless because the chip is already in proximity mode.

## Gesture acceptance (Lenovo)

- A gesture setting must be on, and a listener-enabled flag (toggled by the home screen) must be set.
- Cooldown 1000 ms between accepted gestures. The timestamp moves only for an accepted gesture.
- Horizontal and vertical gestures have separate settings (`gesture_h`, `gesture_v`).
- Direction by rotation is the table already in `FrameGestures.direction`.
- Nothing checks whether a button is being touched or reached for.

## Button lights (Lenovo)

The lights follow the sensor mode; there is no separate light timer.

- **Gesture mode entered:** fade up. Brightness steps 5 % every 100 ms (about 2 s to full), unless the `disable_key` setting is true.
- **Proximity mode entered:** fade down in the same steps to 0, then `LedOff()` (about 2 s).
- **Setting `disable_key` changed:** true fades down; false while in gesture mode fades up (read from code, not observed).
- A fade starts from the last level it set, so a hand arriving halfway through a fade-out turns around from there.

So lit buttons mean gesture mode is active (a wave will count) for up to 60 s after the last activity; dark buttons mean proximity mode (a wave cannot count).

## Lenovo timeline

```
start ---- GS, lights fade up
  | wave / key press: 60 s timer restarts
  | 60 s with none
  v
PS, lights fade down (2 s)       <-- also entered on sleep
  | hand seen (value > 0), not sleeping
  v
GS, lights fade up (2 s)  ... (the approach itself is not a wave)
```

## What FrameRevive does now

FrameRevive follows Lenovo's design, with every rule between the sensor, the lights, the wave keys and the front buttons in one class, `FrontInput`, which has no Android types and is tested by feeding it events (including the real reach below, and one test per rotation). `MainActivity` reports what happened and does what `FrontInput` asks; `TSensorChip` and `LedChip` call the system services, `ProximityHand` reads the proximity sensor, `ButtonFade` steps the lights and `FrameGestures` holds the wave table and cooldown.

| Phase | Chip | What happens |
|---|---|---|
| QUIET | proximity | No waves arrive. A hand (and not asleep): SETTLING. Where a start and scheduled sleep leave the chip. |
| SETTLING | gesture | 3 s after a hand woke the sensor. The wave to the buttons (key 289) is held 1 s and dropped if a button goes down; other waves act at once. Then ACTIVE. |
| ACTIVE | gesture | Waves act at once. 60 s without a wave or a button release: QUIET. |

Alongside the phase, each with its own flag or timer: **in use** (between start and stop; stopping while awake puts the chip back in gesture mode), **asleep** (scheduled sleep: the chip is in proximity mode, a hand is ignored, waking switches nothing, and a stop while asleep leaves the chip in proximity mode), **button quiet** (set by every front button event, cleared 1.5 s later) and **a held wave** (at most one, 1 s).

Every wave key release is judged once, and the first rule that applies wins: canceled, not in use, asleep, screen blocked (gestures off, controls open, not active), no action in this rotation, button quiet (the hand is leaving), cooldown (1 s since the last wave that acted, or a wave is being held), then HOLD (the reach key while SETTLING) or ACT. A held wave is judged again when its second is up and gets a second verdict; a held wave dropped because a button went down, the frame went to sleep, or the app stopped is logged with that reason, and a dropped hold does not use up the cooldown.

Events in: start and stop (the screen is in use or not), sleep, wake, hand, wave key released, front button down and up, and the timers (idle, settle, hold, button quiet). Effects out: the chip mode, the lights, and one verdict per wave release.

**The log.** Every verdict is one event, `gesture/verdict`, with `verdict` (act, hold or ignore), `reason`, `detail` (which part of the screen gate, for screen blocked), `keyCode`, `rotation`, `action` (next, previous or none), `phase`, `msSinceButton`, `msSinceHand` and `resolvesHold`. An act is followed by the usual `gesture/wave` that the controls page's "last gesture" reads. So any picture change or non-change can be explained from the log: find the verdict, read the key, rotation, phase and the times since the last button and hand. Mode switches are `sensor/mode` with the reason.

- **Modes:** a start (the app opening, a reboot, turning the frame) is proximity mode with the lights dark until a hand comes near; Lenovo's app starts lit in gesture mode, which left the buttons on for a minute with nobody there. After a hand, gesture mode; proximity mode again after 60 s idle, back to gesture mode when a hand is seen while awake. Every switch is logged as event `sensor/mode` with the reason (`start`, `idle`, `hand`, `sleep`, `stop`) and the service's result.
- **Activity:** only the key release of a wave (289..292) or of Plus, Minus or Star restarts the 60 s timer. Touches do not.
- **Sleep:** scheduled sleep switches to proximity mode. A hand while asleep is ignored. Waking switches nothing; the chip stays in proximity mode until a hand comes near. When the app pauses for sleep it leaves the chip in proximity mode and starts again without switching; any other pause restores gesture mode, so the chip is never left in proximity mode with nothing watching it.
- **Lights:** dark at start, then fade up (gesture mode) and down (proximity mode), 5 percent every 100 ms from the last level sent. No separate light timer. Touches, key presses and waves do not light them by themselves.
- **Hold (not in Lenovo's app):** for 3 s after a hand wakes the sensor, a wave in the direction of the buttons (key 289, whichever way the frame hangs) is held for 1 s instead of acting at once. If a front button goes down in that second the wave is dropped (logged as a `hold` verdict, then `ignore: button_pressed`); otherwise it acts one second late. Waves in the other direction, and all waves once the sensor has been awake for 3 s, act immediately. See below.
- **Waves:** cooldown 1000 ms, as Lenovo. The earlier extra guard (a wave that finds the buttons asleep only wakes them) and its 8 s awake window are gone; the mode switch does that job.
- **Not copied:** the `disable_key` setting (see below) and the vertical-gesture status accounting.

## Why the Star button can still flip the photo

Reaching for Star looks like a wave to the sensor, in the original and in FrameRevive. The mode switch swallows the first approach after 60 s of quiet, but not the rest of that hand's movement. Seen on 2026-12-06 (event log): a hand woke the sensor at 11:32:06.9, a wave (key 289, to the left on an upside down frame) was read at 11:32:08.0 and started the next picture, and the Star press at 11:32:08.7 landed on the picture still on screen, so it was starred correctly and the slide changed an instant later. The wave came 0.74 s before the press.

What the sensor can tell us: in gesture mode only the wave and its direction (a fixed key code per direction; the display rotation decides what each does). How near the hand is exists only as a near or far flag in proximity mode, and the chip is in one mode at a time, so a wave cannot be judged by distance. What we can use: the direction the reaching hand makes, and the press that follows it. So a wave in that direction, right after a hand arrives, is held for a second to see whether a button follows.

The hand leaving: on 2026-12-06 a Star press at 12:14:39.296 was followed by a wave to the right (key 290, the opposite of the reach) at 12:14:40.003, which moved the picture away from the one just un-starred. Waves while a front button is down, and for 1.5 s after the last button event, are now ignored (logged as `ignore: button_quiet`, with the time since the button).

Not covered: reaching for a button while the sensor has already been awake for more than 3 s (within 60 s of the last wave or press). Holding every wave in that direction would cover it, at the cost of a second's delay for that direction always.

## False hand readings

On 2026-12-06 the lights came on with nobody near. The chip's proximity reading flips to "near" for a few milliseconds with nothing there, often about 13 s after the switch to proximity mode and at other times too. The first logic switched to gesture mode on any near reading and so lit the buttons for a minute. The raw readings (`sensor/proximity` events, each with the phase and the time since the last mode switch) gave these durations:

| Reading | Stayed near |
|---|---|
| false blip, nobody there | 5 ms, 7 ms, 8 ms |
| real passes of a hand | 12 ms, 38 ms |
| a held hand | over 400 ms |

A near reading must now still be near 10 ms later (`FrameGestures.HAND_CONFIRM_MS`) before it counts as a hand, and a far reading in that time cancels it. 10 ms sits between the longest blip seen (8 ms) and the shortest real pass (12 ms). That is a thin margin from few samples, chosen because the two mistakes cost unequally: a blip that runs past it lights the buttons for a minute, but a missed pass loses a gesture. The duration is judged from the sensor's own timestamps, so a busy moment on the slow frame, which can deliver the near and the far together, does not turn a real pass into a blip. The sensor reports only near or far, so there is no distance to average.

Each reading is logged as `sensor/proximity` with `t` set to the time the sensor took it (not the time the app wrote the line), `lateMs` (how late it reached the app), `phase`, `msSinceSwitch` (since the last mode change, by the sensor's clock) and, on a far reading, `nearForMs`, how long the hand had been near. So a pass or a blip can be read straight off the log. Revisit with more logged passes and blips: a time-weighted near fraction with two thresholds would be the next step if hands at the edge of the range flicker.

## Orientations

Only the upside down portrait frame (display rotation 2) has been seen on hardware. Lenovo's key table is used for the other three and is unit tested only.

- **Physical, so unaffected by rotation:** the front buttons and their keys (Plus is always next, Minus always previous), the button lights, the sensor modes, the 60 s idle and the proximity reading.
- **Depends on rotation:** only what a wave key does (`FrameGestures.direction`). Keys 289 and 290 are the sensor's one axis and 291 and 292 the other. In portrait (rotations 0 and 2) 289 and 290 are the left and right waves and 291 and 292 are up and down, which do nothing. In landscape (1 and 3) it is the other way round.
- **The held wave:** it is the key 289 wave, taken to be the direction a hand moves towards the buttons. If the buttons sit on one natural edge of the frame, a hand reaching for them from the middle moves the same way in the sensor's frame whichever way the frame hangs, which is why the key does not change with rotation (the action does: previous when upright, next when upside down). That is a reading of one sighting, not a measurement. In landscape, 289 does nothing at all, so a reach that gives 289 is harmless there; but a reach from along the frame's other axis would give 291 or 292, which are waves in landscape and are not held.
- **Unverified:** whether the buttons are on the natural right edge, which way a hand moves to them from the places people stand, and the landscape key table. Every wave event now logs the display rotation, so a reach seen in another orientation shows which key it used.
- **Turning the frame:** the activity restarts, which stops a held wave, puts the sensor back in gesture mode while the screen is not in use, then starts dark again (quiet) when it is. Nothing carries over that depends on the old rotation.

## Open questions

- Whether a shorter idle than 60 s suits the Star case (the plan is to start at Lenovo's 60 s and tune).
- Whether the hold should cover every wave in the reach direction, not only the first 3 s after a hand arrives; and whether a wave right after a button release (the hand withdrawing) needs the same care. Only one reach was seen so far.
- Whether the lit period is the right signal to show, once tried for a few days.
- `disable_key` is a boolean in the device settings the app syncs with Lenovo's phone app and cloud (the same JSON as `gesture`, `gesture_h`, `gesture_v`, `auto_brightness`, `sleep_mode`). It has no control in the app itself. In the code it only keeps the button lights from fading up when gesture mode returns, fades them down when it turns on, and is reported out as "On" or "Off". The key handlers do not read it, so the buttons still work. Not copied, because FrameRevive has no phone app to set it.
- The system service's own checks (if any) were not read; FrameRevive's calls succeeded without a permission.
