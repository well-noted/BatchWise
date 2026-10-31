# Voice

How speaking to the assistant works on the phone, how to add a provider, and what the options are.

## What exists

- **Hold to talk (default).** The mic on a recipe or prep session is a 48dp button. Press and hold to talk; the button glows and pulses (a still glow when Reduce motion is on). Let go to send; slide away (about 96dp) and let go to cancel. The reply appears in a card above the button and the screen stays usable. Replies that save a recipe get a button ("Show Pepper"); changes have Undo, as in the sheet.
- **Old tap-to-open sheet.** Settings > Assistant > "Use the old tap-to-open voice sheet". The same button opens `VoiceSheet`. TalkBack users always get the sheet by double-tapping, because holding isn't possible with a screen reader.
- **Engines.** Behind two interfaces in `voice/VoiceEngines.kt`:
  - `SpeechToText`: the phone's `SpeechRecognizer` (`SpeechInput`, on-device preferred) is the default.
  - `SpeechOutput`: the phone's `TextToSpeech` (`AndroidTts`) is the default.
- **Settings** (`VoicePrefs`, stored in the phone's local meta table): old sheet on/off, cloud speech-to-text vendor, cloud voice vendor, realtime on/off. All but the first sit behind "Voice engines (advanced)". Defaults need no key and send nothing anywhere.
- **Keys** (`VoiceKeys`): encrypted with the existing `Secrets` (AES-GCM, non-exportable Android Keystore key), the same as the assistant's keys. They are never logged or shown again. If no voice key is saved for OpenAI or Google, the assistant's key from the same company is used.
- **Selection** (`VoiceEngines.resolve`): a cloud engine runs only if it was chosen, the vendor can do the job, a key is saved, and this build implements it (`VoiceEngines.IMPLEMENTED`). Otherwise the phone's is used, and settings says why. **No cloud engine is connected in this version**, so nothing here makes a network call.
- **State machine** (`voice/HoldToTalk.kt`): pure press/hold/release/slide/permission logic, unit tested.

## Who offers what

| Vendor | Speech to text | Text to speech | Realtime |
|---|---|---|---|
| OpenAI | Transcription API (`gpt-4o-transcribe`, Whisper) | TTS API (`gpt-4o-mini-tts`) | Realtime API (WebSocket/WebRTC, speech in and out) |
| Google | Cloud Speech-to-Text; Gemini | Cloud Text-to-Speech (Neural2, Chirp) | Gemini Live API |
| Anthropic | none | none | none: it is the text model behind the assistant only |

Check current model names and prices before building; they change.

## Adding a provider

1. Write a class implementing `SpeechToText` and/or `SpeechOutput` (see `UnconnectedSpeechToText` for the shape). Take the key from `VoiceKeys.key(vendor)`; never log it or put it in a URL.
2. Add the pair to `VoiceEngines.IMPLEMENTED`, e.g. `VoiceCapability.SPEECH_TO_TEXT to VoiceVendor.OPENAI`.
3. Return it from `VoiceFactory.speechToText` / `speechOutput` for that vendor.
4. For speech to text, the interface is the recognizer's: `start()` records, `stop()` finishes and delivers the final text through the callback, `heard` carries partial words, `level` drives the glow, `problem` carries a plain sentence on failure. Streaming to the cloud means capturing audio yourself with `AudioRecord` (RECORD_AUDIO is already declared).
5. Realtime is a different shape (a live two-way audio session rather than one message at a time). It is selected by `VoiceSelection.realtime` but nothing consumes it yet; it would replace the press-and-hold turn with a session and still call the assistant's tools.
6. Add tests for the selection rule; the engine itself needs a real device.

## Options report

**Phone's speech recognition and TTS (current default).** Free, no key, works offline when the language pack is downloaded, nothing leaves the phone with on-device recognition. Quality is good for short commands; voices vary by phone (Google's are the best). Latency is the lowest of any option. Weakness: depends on the phone's Speech Services; accents and kitchen noise can hurt.

**Cloud speech to text.** Better with accents, noise and food words; adds a network hop (roughly 0.5 to 1.5s after you let go) and a small per-minute cost (cents per hour of audio). Voice leaves the phone and the key lives on the phone. Reasonable as an opt-in.

**Cloud TTS.** Clearly more natural than most phone voices. Costs a little per character (a typical reply is a fraction of a cent), adds 300ms to 1s before the first audio unless streamed, and needs a connection in the kitchen. Opt-in only.

**Realtime APIs (OpenAI Realtime, Gemini Live).** Natural back-and-forth with interruption and the lowest end-to-end delay for a conversation, but the highest cost (billed per audio minute, many times the price of text turns), a permanent connection, and the most code (tool calls over the socket, audio focus, reconnects). Worth it only for long hands-free sessions such as Cooking Mode. Not worth it for single commands such as "add two onions".

**Small packaged local TTS (e.g. Piper or Sherpa-ONNX voices).** About 20 to 80 MB per voice plus roughly 10 to 20 MB of runtime libraries per ABI; quality is clearly better than the old robotic voices and near the phone's best, not near cloud voices. Latency is a few hundred ms on a recent phone; free; offline. Licensing: Piper is MIT, but each voice has its own licence (many are CC0 or CC-BY, some research-only), and the models need attribution checks and a per-voice review. Adds APK size or a first-run download and native-library maintenance across Android releases.

**Recommendation.**
1. Keep the phone's recognizer and TTS as the default: they are free, private, fast and already work. Hold-to-talk makes the recognizer's end-of-speech guesswork matter less, because the person decides when they're done.
2. Add cloud speech to text first (OpenAI transcription, with Google as the second), as an opt-in: it helps the one thing the phone does worst, noisy accented kitchen speech, at negligible cost.
3. Add cloud TTS second, only if the phone's voice annoys the user.
4. Skip packaged local TTS unless offline natural voices matter; the size, per-voice licensing and native upkeep outweigh the gain over the phone's voice.
5. Leave realtime until Cooking Mode wants a conversation; the architecture reserves a slot for it.

## Manifest

No change in this feature. `RECORD_AUDIO` was already declared and is requested at first use (hold the mic; the prompt appears, then hold again). No foreground service is needed: listening happens only while the finger is down and the app is on screen, and backgrounding cancels it. The `<queries>` entries for the recognition and TTS services were already present.
