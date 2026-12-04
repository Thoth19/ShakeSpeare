# 🎭 ShakeSpeare

Type by waving your phone through the air in the shape of letters. It is not accurate,
and that's the point.

## How it works

1. Hold the big button (or the **volume-down** key) and draw a letter in the air.
2. Let go. The motion is turned into a 2D trace, shown on screen, and matched against
   letter templates with a simplified [$1 Unistroke Recognizer](https://depts.washington.edu/acelab/proj/dollar/index.html).
3. The best guess is typed. A horizontal stroke **left→right** types a space,
   **right→left** deletes.

### Modes

- **Accelerometer** (default, the authentic way): hold the phone upright with the screen
  facing you and move the *whole phone* without tilting it. Linear acceleration is
  integrated twice to get position. To fight drift, it assumes the phone is still at the
  start and end of the gesture, so stop moving before you let go.
- **Gyro (cheat)**: aim the back camera at a wall like a laser pointer and draw by
  pointing. This uses the gyroscope, so it works noticeably better.

### Teach mode

Pick `Teach: X` in the dropdown and draw a letter a few times. Your samples are saved and
used next to the built-in shapes. This helps a lot in accelerometer mode, because real
accelerometer traces look nothing like the ideal letters. The **Cheat sheet** button shows
the built-in shapes; start at the green dot.

## Building

Requires JDK 17+ and the Android SDK (platform 35, build-tools 35).

```sh
# point Gradle at the SDK (or set ANDROID_HOME)
echo "sdk.dir=C:\\\\Users\\\\<you>\\\\AppData\\\\Local\\\\Android\\\\Sdk" > local.properties
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

### Installing on a Pixel

Enable **Developer options** (Settings → About phone → tap *Build number* 7 times), turn on
**USB debugging**, plug in, then:

```sh
./gradlew installDebug        # or: adb install app/build/outputs/apk/debug/app-debug.apk
```

Or copy the APK to the phone and open it (allow "install unknown apps" when asked).

## Code tour

| File | What it does |
| --- | --- |
| `MotionTracer.kt` | Sensor capture and integration to a 2D trace (accel and gyro) |
| `Recognizer.kt` | $1-style recognizer: resample, uniform scale, small rotations |
| `Templates.kt` | Built-in letter strokes |
| `StrokeView.kt` | Draws traces and cheat-sheet glyphs |
| `MainActivity.kt` | UI, hold-to-draw, teach mode, persistence |
