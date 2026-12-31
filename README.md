# Ak33 — 100% Mobile-Only Build & Offline Setup (No PC Needed)

Build the **Ak33** `.apk` directly from your Android phone browser using free **GitHub Actions**, then import all offline AI models directly from your phone's **Downloads** folder using buttons inside the app.

## Part 1: Build `Ak33.apk` From Your Mobile Phone (Zero PC)
1. Open [github.com](https://github.com) in Chrome on your phone (sign in / create a free account).
2. Create a new repository named `Ak33VoiceAI`.
3. Upload the contents of this ZIP into the repository (ensure `.github/workflows/build-apk.yml` is included).
4. Open the **Actions** tab → tap **Build Ak33 Android APK** → tap **Run workflow**.
5. Wait ~3–5 minutes for the green checkmark → scroll to **Artifacts** → download **`Ak33-Offline-VoiceAI-APK`** → unzip and install the `.apk` on your phone!

## Part 2: Download 5 Offline Models Directly on Your Phone
Download these 5 files on your mobile browser (use free **ZArchiver** from Play Store to extract the two `.tar.bz2` archives into folders):

1. **Ak33 Brain (`.litertlm`):** From Hugging Face `litert-community` (e.g. `gemma-4-E2B-it.litertlm` or `gemma3-1b-it-int4.litertlm`)
2. **Silero VAD:** `https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx`
3. **Owner Voice Lock:** `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx`
4. **Whisper ASR (unzip into folder):** `https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.en.tar.bz2`
5. **Piper Human TTS (unzip into folder):** `https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-lessac-medium.tar.bz2`

## Part 3: Import & Start Ak33 Offline
1. Open **Ak33** → go to **Models** tab → tap **Import File / Import Folder** for each of the 5 items until all 5 turn green.
2. Tap **Initialize Ak33 Offline Engines**.
3. Open **Voice Lock** tab → record 3 voice samples.
4. Turn on **Airplane Mode** → open **Ak33** tab → tap **Start Ak33** → say **"Ak"**!
