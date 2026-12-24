# Handoff: HyperUndercover for Android

**Last updated 24 Dec 2026.** This file explains what has been built, how it works, what is tested and
what to do next. For the full feature comparison and design decisions, see `ANDROID_PLAN.md`.

## In short

An Android app for live interviews and meetings. It hears the question, transcribes it and shows an
answer in the same format as the HyperUndercover desktop app, with your resume applied. It is built on
HearoPilot's code (Apache 2.0, credited in `NOTICE`).

**Status:**
- **Works:** the debug APK builds, installs and runs on the user's OnePlus (Android 13).
- **Tested on an emulator, not with real keys:** the core flow (listen, transcribe, answer) ran against a fake server.
- **Main open problem:** during a call on the same phone, Android silences the app's mic.
  A test button for this is built but has not been run yet (see "Open problem").

## Where things are

| What | Where |
|---|---|
| Code (GitHub repo, **public** since at least 24 Dec 2026) | `github.com/plaethos99/hyperundervover_android`, branch `main` |
| Same code in the desktop repo | `android-app/` on branch `claude/android-combined-764083` (not pushed). Commits since the desktop repo's `ab6c9f1` |
| Working copy with APKs | `C:\Users\Admin\Downloads\HyperUndercover-Android` |
| Downloads | GitHub release `v0.2.0`: both APKs and the unsigned IPA |
| iPhone app | `ios/` (see "iPhone app") |
| Full APK | `HyperUndercover-debug.apk` in that folder (built 24 Dec) |
| APK without the accessibility service | `HyperUndercover-test-no-captions.apk` (built 24 Dec, same code) |
| Desktop app it copies from | `C:\Users\Admin\Downloads\hyperundercover` |
| HearoPilot (read-only reference) | `C:\Users\Admin\Downloads\HearoPilot-App` |

The desktop repo's own history was **not** pushed, because it tracks `my.env` and `LICENSE_KEY.txt`.
Only the `android-app` folder and its history went to GitHub. Keep it that way.

## What the app does

| Screen | What it does |
|---|---|
| **Interview mode** | Hears each question and answers in the desktop's three parts: SHORT ANSWER, DETAILED ANALYSIS, CLOSING REMARKS. **Auto** answers when you stop talking. **Tap to answer** waits for ANSWER. After ANSWER, what you say is saved as your own answer until DONE. You can also type a question or send a photo. **End** saves the session, and **Analyze** scores it like desktop |
| **Meet mode** | HearoPilot's meeting screen: live transcript, name alerts, an **Answer** button for a short spoken reply, insights, translation, and a report with export at the end |
| **Snap** | Solves a photo, a gallery image, a shared screenshot or a capture of the phone's screen. Opens as a chat, so you can ask follow-ups |
| **Chat** | A normal chat with images, saved threads and stop/copy |
| **Resume, Custom prompt, Job description** | The desktop's panels. The resume goes into every interview answer. The custom prompt replaces the built-in one. Skill prompts are optional extras |
| **Settings** | API keys, web search on or off, block screenshots of the app, on-device models, and HearoPilot's other settings |

## How it works

### Interview mode, step by step
1. `InterviewActivity` asks for the mic. If **Phone audio** is chosen, it also asks for screen-capture consent.
2. It starts `InterviewService`, a foreground service that keeps running with the screen off.
   Its lock-screen notification has Answer, Done, Solve screen and End.
3. `VoiceCapture` reads audio through `AudioCapture`, which picks the mic or phone audio (see below).
4. Silero cuts the audio into phrases using the desktop's 800 ms pause rule. If Silero cannot load,
   the desktop's loudness check (`EnergySegmenter`) takes over.
5. `SpeechToText` transcribes each phrase with Groq `whisper-large-v3-turbo`, in English at
   temperature 0, the desktop's exact settings. Settings can put **Cartesia** (`ink-whisper`) first
   instead. If the first service fails or is rate-limited, `FailoverTranscriber` asks the other one
   when it has a key, then OpenRouter.
6. `InterviewEngine` (pure Kotlin, unit-tested) holds the desktop's Auto, Manual, Question and Answer logic.
7. `AssistResponder` sends the question the way the desktop's `ModelRouter` does:
   - Model: `deepseek-flash`, temperature 0.5, 8000 tokens, thinking off, and the last 15 messages for follow-ups.
   - Prompt: the desktop system prompt (or your custom prompt), then the resume block, then the job description.
   - Web search: if on, a filtered "From the web" section is added to the end, using the desktop's rules.
   - Fallback: if DeepSeek fails, OpenRouter models answer next, then the on-device model with a short prompt.
8. The answer streams onto the screen and into the notification.
   Questions, answers and your own replies are saved in `assist.db`.

### Prompts stay the same as desktop
`app/src/main/assets/desktop/` holds the desktop's prompts, word for word: the system prompt, vision
instruction, web prompts, analysis prompt, resume block and skill prompts. They are generated by
`tools/sync-desktop-prompts.js`. Never edit them by hand. After a desktop prompt changes, run:

```bash
node tools/sync-desktop-prompts.js C:/Users/Admin/Downloads/hyperundercover
```

### How the app hears the call
Chosen on the Home screen. `AudioCapture` and `MicStatus` are in `data/.../assist/`.

| Option | How it works | Limit |
|---|---|---|
| **Phone mic** | Normal mic. Marked private so it takes priority over another app using the mic | Android silences it during a call or voice chat on the same phone |
| Phone mic + accessibility permission | Uses `VOICE_RECOGNITION`. Android's docs say this may work during a call with the app on screen | **Did not work on the user's OnePlus** |
| Phone mic + a saved test result | Uses whichever source the mic test found working | The test has not been run yet |
| **Phone audio** | Captures sound playing on the phone (`AudioPlaybackCapture`) | Not call audio, by Android's rules. Many voice apps count as calls |
| **Meet captions** | `MeetCaptionService` reads Meet's on-screen captions through accessibility | Meet only. Never tested with real Meet. It guesses which text is the caption |

`MicStatus` spots silenced audio, even when Android does not report it, by looking for samples that
are exactly zero. Interview mode shows a **Sound** meter, a **Heard** count and a red message saying
what is blocking the audio.

### API keys and security
- Keys are typed in Settings and stored encrypted with an Android Keystore key (`SecretCipher`).
- No keys are built into the APK. Firebase and HearoPilot's build-time keys were removed.
- Debug builds only: the app can read `endpoints.txt` (a test server) and `mic_input.wav` (test audio)
  from its external files folder. Release builds ignore both.

## Open problem: calls on the same phone

What the user saw on the OnePlus (Android 13), during a phone call and during ChatGPT voice:
- The red message appeared, the Sound bar stayed empty and Heard stayed at 0.
- It stayed silent with the accessibility permission on as well.

Next step: on the Home screen, choose **Phone mic** and tap **Test mic during a call** during a test
call on speaker. It tries 6 mic sources and saves the first one that hears anything.
- **A source works:** use it. If it is Camcorder or Voice call, check that the other person can still
  hear you, because those can take the mic from the call.
- **Nothing works:** the phone blocks the mic in calls, and no normal app can get past that. The
  remaining options are **Meet captions** for Meet calls, or running the call on a second device on
  speaker next to this phone.

## iPhone app

`ios/` is a separate app in Swift (iOS 16 or newer). It uses the same desktop prompt files as Android.

| Part | Where |
|---|---|
| Logic, ported from the Android `domain` module, with 24 tests | `ios/Core` |
| Screens, mic, Keychain and saved sessions | `ios/App` |
| Project file for XcodeGen | `ios/project.yml` |
| Build job on a GitHub Mac | `.github/workflows/ios.yml` |

**Has:** Interview mode (Auto and Tap to answer), Meet mode, chat, photos and camera, resume, job
description, custom prompt, skills, web search, saved sessions, Analyze and export.

**Does not have:** call or phone audio, Meet captions and screen capture (iOS does not allow them, or
needs much more work), on-device models, translation, insights, name alerts and lock-screen buttons.
Voice detection is the desktop's loudness check, not Silero.

**Testing:** the logic tests pass and the app compiles. It has **never been run** on an iPhone or a
simulator, and never with real keys.

**Build:** every push that changes `ios/` builds an IPA. To attach one to an existing release:

```bash
gh workflow run ios.yml -R plaethos99/hyperundervover_android -f release_tag=v0.2.0
```

The IPA is unsigned. Sideloadly or AltStore signs it with the user's Apple ID. A free Apple ID needs a
refresh every 7 days.

## Install notes
- The full APK has an accessibility service. Play Protect can block sideloaded apps that ask for it,
  which first showed up as "App not installed". The user got it installed afterwards.
- If Android says the permission is restricted: open the app's App info, tap the three dots, then
  **Allow restricted settings**.
- Install over the old version to keep keys and resume. Both APKs use the same package name and debug key.

## Testing so far

| Done | Not done |
|---|---|
| 99 unit tests pass (`./gradlew :domain:test`) | Real Groq, Cartesia, DeepSeek or OpenRouter calls |
| Emulator with a fake server: Interview Auto and Tap to answer, resume in the request, End, Analyze, Meet mode, chat, Snap by share, encrypted keys | A real interview with real speech |
| Real phone: installs and runs. It detects and reports the silenced mic | The mic test, Meet captions, Phone audio |
| | Lock screen, camera, screen capture, headset button, web search, on-device models |

## Building

You need JDK 17 or newer (this PC has `C:\java-21`), the Android SDK at `D:\androidsdk` with NDK
29.0.13113456 and CMake 3.31.6, and llama.cpp tag `b9574` (this PC has `C:\Users\Admin\Downloads\llama.cpp-master`).
Set these in `local.properties`, which is not in git:

```properties
sdk.dir=D\:\\androidsdk
llama.dir=C\:/Users/Admin/Downloads/llama.cpp-master
cxx.jobs=3
```

```bash
./gradlew assembleDebug
./gradlew assembleDebug -PnoCaptions
```

The second command builds the version without the accessibility service.
The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

Things learned on this PC:
- **Build from `C:\Users\Admin\Downloads\HyperUndercover-Android`, not the worktree.** The worktree path is
  too long for Windows and broke one build.
- **An APK near 180 MB has empty padding** from repeated builds. Delete `app/build/outputs/apk/debug` and
  `app/build/intermediates/incremental/packageDebug`, then build again. The right size is about 138 MB.
- **Memory is tight.** Use `cxx.jobs=3` and
  `--max-workers=2 -Dorg.gradle.jvmargs=-Xmx2g -Pkotlin.daemon.jvmargs=-Xmx1500m`.
  The first full native build takes about 25 minutes. Later builds take 1 to 3 minutes.
- The test emulator was deleted at the user's request. To test again, create one on E or F, not C.
- To update the GitHub repo from the desktop repo, push only the Android folder, never the branch:

```bash
git push https://github.com/plaethos99/hyperundervover_android.git "$(git subtree split --prefix=android-app HEAD):refs/heads/main"
```

## Known gaps
- Cartesia always hears English, because its upload endpoint cannot detect the language. In Meet mode,
  Groq detects the language.
- Meet mode on Android uses only the chosen speech service. The backups work in Interview mode, and in
  both modes on iPhone.
- Cartesia's newer Ink 2 model is not used. It needs a live audio stream, and the app sends one phrase at a time.
- New screens are in English only.
- Job description import does not read PDF files.
- Package and class names still say HearoPilot or Libellula inside the code. Users see HyperUndercover.
- Only Interview mode has lock-screen buttons. Meet mode's Answer is in the app only.
- The Android Gradle plugin is 8.4, which warns about SDK 35. It still builds.
