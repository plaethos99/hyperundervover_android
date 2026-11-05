# HyperUndercover for Android: plan and status

The Android app combines this desktop app with HearoPilot. It lives in `android-app/` and shares
no code with the Electron app. Only the prompts are copied, by `android-app/tools/sync-desktop-prompts.js`.

This replaces the earlier plan, which described a new app from scratch. Its history is in git.

## User decisions

| Question | Decision |
|---|---|
| What to build from | Extend HearoPilot's code (Apache 2.0, credited in `android-app/NOTICE`) |
| Modes | Separate **Interview mode** and **Meet mode** on the Home screen |
| Meet mode answers | Short spoken reply from the transcript and meeting brief |
| Interview mode answers | The desktop's three-part format, with the desktop prompt word for word and the resume |
| On-device models | Kept, as optional downloads |
| Which model answers first | DeepSeek Flash, then the OpenRouter models, then the on-device model |
| Floating window | **Not built.** The user joins from the Meet app, opens this app directly and does not share their screen |
| Where Meet runs | Sometimes on another device, sometimes on this phone. Both must work |
| Final location | A copy in its own folder, separate from `hyperundercover` and `HearoPilot-App` |

## Feature comparison

### In both apps

| Feature | Desktop | HearoPilot | Combined app |
|---|---|---|---|
| Interview answers | Full three-part answer with resume | None | Desktop |
| Meeting answers | Answers detected questions | Answer button with transcript and brief | HearoPilot |
| Transcription | Groq, English, sent when you stop talking | Groq, any language, in 10-second batches | Desktop for interviews (faster), HearoPilot for meetings (cheaper) |
| Speech detection | Loudness check | Silero | Silero with the desktop's 800 ms pause. The loudness check is the fallback |
| Answer model | DeepSeek Flash | Claude Haiku with backups | DeepSeek first, with HearoPilot's backup chain |
| Hallucination filter | `isTranscriptJunk` | None | Desktop's list, in both modes |
| End of session | Analyze score | Meeting report and export | Both: score for interviews, report for meetings |
| Saved sessions | Text files | Database, search, editing | Meetings as in HearoPilot. Interviews in their own tables, with search and desktop-style text export |
| API keys | `.env`, packed into the exe | Build file or plain settings | Typed in Settings, encrypted with an Android Keystore key, never in the APK |

### Desktop features carried over

Auto and tap-to-answer voice, Question and Answer modes (your spoken reply is recorded), mic pause,
typed questions, AI chat with images, screenshot solving, web search with its "From the web" filters,
follow-up history, session transcript, Analyze, custom prompt, resume, skill prompts, job description.

The desktop's job description screen is not connected in `main.js`. It works on Android: paste it, or
import a text, Markdown or Word file. PDF import is not done, because Android has no built-in PDF
text reader. When a resume is loaded, the desktop's "30 years of experience" line is left out,
because the resume block says experience comes from the resume.

### HearoPilot features carried over

Name alerts, meeting brief, live translation, live insights and tasks, four recording modes, global
search, inline editing, meeting report with Markdown, HTML and PDF export, on-device speech and AI
models, 25 UI languages (new screens are English only for now), dark mode, recording with the
screen off.

### Things that work differently on Android

| Desktop feature | Why | What the app does |
|---|---|---|
| Hearing call audio directly | Android blocks other apps from capturing call audio | Phone mic, or Meet captions |
| Listening during a call on this phone | Android gives the mic to the call. Other apps get silence ([docs](https://developer.android.com/media/platform/sharing-audio-input)) | Reads Meet's captions through an accessibility permission. The app also warns when the mic is silenced |
| Hidden windows, cursor hiding | No phone equivalent, and not needed | A setting that blocks screenshots of the app |
| Browser and meeting windows | Not worth rebuilding. Their code that disguises the browser from websites was not copied | Normal browser or the Meet app |
| Mem0 memory | Needs a Python server | Search across past sessions |
| Keyboard shortcuts | No keyboard | Notification buttons that work from the lock screen, and a headset button |

Left out on purpose: Firebase tracking, HearoPilot's API keys built into the APK, and desktop code
that is not reachable from `main.js` (resume builder, remote desktop, old Gemini helpers).

## Architecture

HearoPilot's layers are kept: `app` (UI, services, Hilt), `presentation`, `domain` (pure Kotlin),
`data`, `feature-stt`, `feature-llm`, `lib-sherpa-onnx`, `lib-llama-android`.

New code:

| Where | What |
|---|---|
| `domain/.../assist/InterviewEngine.kt` | The interview flow, ported from `AutoVoiceHelper` and `main.js`. Also `CaptionLines` |
| `domain/.../assist/AssistResponder.kt` | Port of `ModelRouter`: same prompts, temperatures and limits, with the web section |
| `domain/.../assist/AssistPrompts.kt` | System prompt, resume block, job description, junk filter, answer blocks, transcript text |
| `domain/.../assist/WebNotes.kt` | The desktop's web line filters |
| `domain/.../assist/FailoverTranscriber.kt` | Groq first, OpenRouter backup, with the circuit breaker and hedging rules |
| `domain/.../assist/EnergySegmenter.kt` | The desktop's loudness-based speech detection |
| `data/.../assist/` | Saved context, interview and chat database, Meet captions hand-off, mic silence status |
| `data/.../security/SecretCipher.kt` | Encrypts API keys |
| `feature-stt/.../MeetCaptionSttDataSource.kt` | Lets Meet mode use captions as its words |
| `app/.../assist/` | Mic capture, foreground service, Meet caption service, screen capture, chat runner |
| `app/.../ui/assist/` | Home, Interview, session history, chat, snap and editor screens |
| `app/src/main/assets/desktop/` | The desktop's prompts, word for word. Generated, never edited by hand |

Requests the app makes are the desktop's:

| Request | Settings |
|---|---|
| Transcription | Groq `whisper-large-v3-turbo`, temperature 0, English |
| Voice answer | `deepseek-flash`, temperature 0.5, 8000 tokens, thinking off, up to 15 history messages |
| Typed answer | Same prompt, temperature 0.2, 8192 tokens |
| Chat and images | No persona, resume block only, temperature 0.2 |
| Analyze | `SESSION_ANALYSIS_PROMPT`, temperature 0.2, 3000 tokens |

Debug builds can read `endpoints.txt` (test server) and `mic_input.wav` (test audio) from the app's
external files folder. Release builds ignore both.

## Build notes

- See `android-app/README.md`. `local.properties` needs `sdk.dir` and `llama.dir`.
- This PC has `D:\androidsdk`, JDK 21 at `C:\java-21` and llama.cpp b9574 at `Downloads\llama.cpp-master`.
- The full native build takes about 30 minutes with `cxx.jobs=3` and needs several GB of free memory.
  Without that limit it failed here with "Allocation failed".
- The worktree path is long, so it uses `cxx.dir` with a short folder. The path of the separate copy is short enough.

## Status

A debug APK builds (133 MB, ARM 64-bit). No API keys, `.env` files or personal prompts are inside it.

All tests below used a local fake server in place of Groq and DeepSeek, and a recorded question in
place of the mic. **Nothing has run with real API keys, a real mic or a real phone yet.**

### Tested and working

Unit tests: 97 pass (`./gradlew :domain:test`), covering the interview flow, prompts, failover, web
filters, caption line handling and speech detection.

On an Android 16 emulator (x86_64 running the ARM build through translation):

| What | Result |
|---|---|
| Onboarding, Home screen, Interview and Meet modes | Work |
| Interview, Auto | Heard the question, Silero cut it, transcribed it, answer shown as the three desktop blocks |
| Interview, tap to answer | Nothing sent to the AI until ANSWER was pressed. Then ANSWER became DONE and the state showed "You're speaking" |
| Answer request | `deepseek-flash`, 0.5, 8000 tokens, thinking off, desktop prompt present |
| Transcription request | `whisper-large-v3-turbo`, English, temperature 0, valid WAV |
| Resume | The saved text reached the request, inside the desktop's resume block |
| End and Analyze | Service and notification stop, session opens, report saved. 0.2 and 3000 tokens |
| Meet mode | Question appeared in the transcript. Answer went to DeepSeek first and showed the reply. Stop worked |
| Chat | Works, with no persona prompt and the resume block only |
| Snap via share | Image reached `deepseek-flash` as an image request and opened as a chat |
| API keys on disk | Encrypted. The plain text is not in the settings file |
| Captions permission | The app correctly shows it on and off |

### Not tested

- **Real Groq, DeepSeek or OpenRouter calls.** Web search, including its "From the web" section,
  has only had its filters unit-tested.
- **A real mic, including speech in a noisy room.** Silero has only heard one clean recording.
- **Reading real Meet captions.** Meet is not on the emulator. Meet's screen layout is not a public API, so
  `MeetCaptionService` makes a best guess at which text is the caption, and it may need adjusting on a
  real phone. Debug builds log what it sees. Captions probably stop if Meet is not visible, so
  split screen is likely needed.
- **Whether Android allows the mic during a call once the accessibility permission is on.** Android's docs suggest
  it might. The app reports silence if not.
- **The lock screen.** The emulator had no lock screen set. The notification is set to public and the
  Interview screen is set to show over the lock screen, but neither was seen locked.
- **Camera, gallery picker, phone screen capture and notification buttons.**
- **Headset button.** It may not work without audio playing.
- **Typed questions in Interview mode, the OpenRouter backup, and on-device models** on any device.
- **Meet mode on the lock screen.** Only Interview mode has lock-screen controls.

### Open: install fails on the user's phone (OnePlus, Android 13)

The APK shows "App not installed" when sent through Telegram. HearoPilot installed the same way, and
this APK adds the accessibility service. Play Protect can block sideloaded apps from messaging apps
that ask for accessibility, so that is the leading suspect. It is not confirmed.
`./gradlew assembleDebug -PnoCaptions` builds the same app without the service, as a test.

### Hearing when the mic is busy (built, not tested on a device)

Both modes use `AudioCapture`, following [Android's sharing rules](https://developer.android.com/media/platform/sharing-audio-input):

| Situation | What the app does | Limit |
|---|---|---|
| Another app using the mic, no call | Records as privacy-sensitive, which takes priority | The other app gets silence |
| Call or meeting on this phone | With the accessibility service on, uses `VOICE_RECOGNITION` | Android says the app must be on top. Hears only what reaches the mic, so the call must be on speaker. Needs the build Play Protect may block |
| Sound playing on this phone | "Phone audio" uses `AudioPlaybackCapture`, with consent each session | Media, game and unknown usages only. Android does not allow call audio, and apps can opt out |
| Call on this phone, no speaker | Meet captions | Best guess at Meet's layout. Meet must stay visible |

An ordinary app cannot capture phone call audio directly. Only pre-installed privileged apps can.

First real phone results (OnePlus, Android 13):

- The full APK installs and runs.
- During a call, Android silences the mic, and the app detects and reports it. The user reports it is
  still silenced after the accessibility permission was turned on, so Android's documented route did not work.
- `MicProbe` (Home, "Test mic during a call") tries every mic source on the phone and saves the first one
  that hears sound. It has not been run yet. If none does, the mic route is closed on this phone,
  leaving Meet captions for Meet calls and a second device for everything else.

### Known gaps

- New screens are in English only. The false "your data never leaves" wording was removed from all
  languages, so those lines also show in English.
- Job description import does not read PDF files.
- Some internal names still say HearoPilot or Libellula (package names, class names). Users see HyperUndercover.
- The Android Gradle plugin is 8.4, which warns about SDK 35. It builds fine.

### Next steps

1. Install on a real phone, add real keys and run a mock interview.
2. Join a real Meet call on the same phone, turn on captions and adjust `MeetCaptionService` from the debug log.
3. Check the lock screen, camera and screen capture.
