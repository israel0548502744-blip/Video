# Vidzy: working notes for Claude

- Talk to the user in Hebrew. UI strings are Hebrew, RTL.
- Git: local commits only. **Never push without the user's explicit approval.** Branch `claude/loving-gates-skffk9`.
- Look: Sculpzy's design language in black and white only. No color anywhere; errors are shown with
  inverted (white) chips and icons. All components are in `ui/Theme.kt`; reuse them.
- Never claim something works on the phone without a real run. State what was tested and how.
- Every long step runs inside `Run.stage(...)`, so it shows up in reports and the benchmark.
- Logs never contain secrets (Redact) or full prompts unless the user enabled it (Prefs.promptForLog).
- Build: `cd android && ./gradlew assembleDebug testDebugUnitTest`; screenshots land in
  `android/app/build/screenshots/`. Look at them after UI changes.
- docs/HANDOFF.md has the current state, what is unverified, and how to build a model pack.
