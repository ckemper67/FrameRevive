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

FrameRevive follows Lenovo's design (`FrameSensorMode`, `ButtonFade`, `ProximityHand`, `FrameGestures`).

- **Modes:** gesture mode on resume, proximity mode after 60 s idle, back to gesture mode when a hand is seen while awake. Every switch is logged as event `sensor/mode` with the reason (`start`, `idle`, `hand`, `sleep`, `stop`) and the service's result.
- **Activity:** only the key release of a wave (289..292) or of Plus, Minus or Star restarts the 60 s timer. Touches do not.
- **Sleep:** scheduled sleep switches to proximity mode. A hand while asleep is ignored. Waking switches nothing; the chip stays in proximity mode until a hand comes near. When the app pauses for sleep it leaves the chip in proximity mode and starts again without switching; any other pause restores gesture mode, so the chip is never left in proximity mode with nothing watching it.
- **Lights:** full brightness at start, then fade up (gesture mode) and down (proximity mode), 5 percent every 100 ms from the last level sent. No separate light timer. Touches, key presses and waves do not light them by themselves.
- **Waves:** cooldown 1000 ms, as Lenovo. The earlier extra guard (a wave that finds the buttons asleep only wakes them) and its 8 s awake window are gone; the mode switch does that job.
- **Not copied:** the `disable_key` setting (see below) and the vertical-gesture status accounting.

## Open questions

- Whether a shorter idle than 60 s suits the Star case (the plan is to start at Lenovo's 60 s and tune).
- Whether the lit period is the right signal to show, once tried for a few days.
- `disable_key` is a boolean in the device settings the app syncs with Lenovo's phone app and cloud (the same JSON as `gesture`, `gesture_h`, `gesture_v`, `auto_brightness`, `sleep_mode`). It has no control in the app itself. In the code it only keeps the button lights from fading up when gesture mode returns, fades them down when it turns on, and is reported out as "On" or "Off". The key handlers do not read it, so the buttons still work. Not copied, because FrameRevive has no phone app to set it.
- The system service's own checks (if any) were not read; FrameRevive's calls succeeded without a permission.
