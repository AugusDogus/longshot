# Longshot device tests

Open Git Bash in this checkout. Build and install on the Pixel 7.

```bash
export ANDROID_SERIAL=27231FDH2005K7
export JAVA_HOME='C:/Program Files/Eclipse Adoptium/jdk-17.0.21.10002-hotspot'
./gradlew assembleDebug testDebugUnitTest lintDebug
bash tools/devtest/run.sh install
bash tools/devtest/run.sh run com.android.settings 'Settings main list' --hold -- -S -a android.settings.SETTINGS
```

The runner temporarily enables Longshot if needed, drives the controls using their debug-logged positions, and takes a reference screenshot after slow swipes reach a stable bottom. It writes the frames, trace, checker output and reference to `C:/Users/User/.t3/projects/longshot-testrun/results/` and appends a row to `results.tsv` in the parent directory. Omit the launch arguments to capture the page already on screen.

- Use '--more 3' for three taps, '--hold' to capture continuously, or '--stop' to start continuous capture and tap Stop. To test a deliberate early save, add '--expect manual_save --bottom-swipes 0'. The default waits for the end and expects at least one verified seam.
- Use '--bottom-start 80' if a reply box or other overlay intercepts reference swipes. The number is the percentage down the selected area where the swipe starts, and the default is 90.
- Add '--rotation 1', '--density 356', '--font 1.3', '--night no', or '--navigation 3-button' before '--'. The runner restores settings on exit. '--split TASK 0' uses SystemUI's split-screen command when the device exposes it. The task must already exist and the device must start fullscreen.
- On Pixel Launcher, you can also enter split screen from Recents, tap the pane to capture, and run with its package name and no launch arguments.
- Use '--rotate --expect window_changed,swipe_interrupted --bottom-swipes 0' to rotate during a swipe.
- Use '--splice-band' for an edge-to-edge app with chrome moving elsewhere in the overlap. The checker also reports the full overlap separately. '--bottom-inset=64' excludes the system gesture indicator from a fullscreen bottom reference when it occupies the final 64 pixels.
- Launch the debug-only native fixture with '-- -f 0x10008000 -n dev.longshot.pixel/.DebugFixtureActivity --es fixture sheet'. Use 'dialog' for a separate scrollable dialog, 'secure' for a protected window, or 'long' for the working-size limit.

## App sweep

```bash
bash tools/devtest/run.sh sweep tools/devtest/scenarios.tsv
```

The sweep runs each installed package in order. Edit the tab-separated app, scenario, intent action and URL columns to point at the test plan's screens. Use '-' for a launcher intent's URL. For screens that need sign-in or navigation, open the screen by hand, then run that scenario without launch arguments. Use test accounts and public content.

## Recheck a capture

```bash
"$JAVA_HOME/bin/java.exe" tools/devtest/Checker.java --selftest
"$JAVA_HOME/bin/java.exe" tools/devtest/Checker.java "$trace" "$trace/saved.png" "$trace/bottom.png"
```

Set `trace` to a result directory. The checker reports RGB mean absolute error on a 0–255 scale for each overlap and the best offset within eight pixels. Identical same-position rows supply no motion evidence. The bottom check compares the last 384 rows of the target against the saved tail, trimming a narrow scrollbar gutter on both sides. Use a static page and the same window position for the reference. Dynamic content, blank bottoms, and changes to the target bounds can make that comparison inconclusive. For app stops with a reason, the runner checks the expected reason and whether Longshot showed a message.
