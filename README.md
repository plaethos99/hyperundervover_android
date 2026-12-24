# HyperUndercover for Android

A live interview and meeting assistant for your phone. It combines the HyperUndercover desktop
app with HearoPilot. See `NOTICE` for credits and `LICENSE` for the Apache 2.0 license.

## What it does

- **Interview mode.** Hears each question and shows the desktop's full three-part answer, with
  your resume applied. Answers come automatically or when you tap ANSWER. After that, what you
  say is saved as your own answer. Analyze scores the session at the end.
- **Meet mode.** Keeps a live transcript and alerts you when your name comes up. Tap Answer for a short
  reply you can say out loud. You get a meeting report at the end, with Markdown, HTML and PDF export.
- **Snap.** Solves a photo, an image from your gallery, a shared screenshot or a capture of the
  phone's screen.
- **Chat.** A normal chat with images and saved threads.
- **Also:** web search, resume, job description, custom prompt, skill prompts, live translation,
  live insights, global search, and optional on-device speech and AI models.

## How it hears the call

| Where the call runs | What to choose | How it works |
|---|---|---|
| Laptop or another device | Phone mic | Keep the call on speaker near the phone. |
| This phone | Meet captions | Android silences other apps' mics during a call, so the app reads Meet's captions through an accessibility permission. Turn captions on in Meet and use split screen so they stay visible. |

## API keys

Type your keys in the app's Settings. They are stored encrypted with an Android Keystore key.
They are never built into the APK and never belong in this project.

- **Groq or Cartesia:** transcription. One is enough; the other works as a backup
- **DeepSeek:** answers, chat, images and web search
- **OpenRouter (optional):** backup transcription and backup answers

## Build

You need JDK 17 or newer, Android SDK 35, NDK 29.0.13113456, CMake 3.31.6 and the llama.cpp
source at tag `b9574`.

Create `local.properties`:

```properties
sdk.dir=D\:\\androidsdk
llama.dir=C\:/path/to/llama.cpp
# Optional. Use a short path for native build files if Windows hits its 260-character limit.
cxx.dir=C\:/temp/hucxx
# Optional. Compile fewer files at once if the native build runs out of memory.
cxx.jobs=3
```

If you leave out `llama.dir`, the build looks for a `llama.cpp-master` folder beside this project.

```bash
./gradlew assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. It is ARM 64-bit only.

## Tests

```bash
./gradlew :domain:test
```

## Keeping answers the same as desktop

`app/src/main/assets/desktop/` holds the desktop app's prompts, word for word. Do not edit them
by hand. After a desktop prompt changes, run this with the path to the desktop repo:

```bash
node tools/sync-desktop-prompts.js /path/to/hyperundercover
```

Add `--check` to only compare them.

## iPhone app

The iPhone version is in `ios/`. GitHub Actions builds it as an unsigned IPA. See "iPhone app" in `HANDOFF.md`.
