# Marin AI — Talking AI character (Android)

Marin Kitagawa is a talking AI friend who chats with you in **Bangla and English**, speaks her replies in a female voice, listens when you talk, and **remembers you** from one day to the next.

## Install the APK / এপিকে ইনস্টল

1. On your phone open the GitHub **Releases** page of this repository → **Marin AI (latest APK)** → download **MarinAI.apk**.
   (The APK is also on the **Actions** tab → latest "Build Marin APK" run → *MarinAI-apk* artifact.)
2. Open the file. If Android asks, allow "Install unknown apps" for your browser or file manager.
3. Open **Marin AI**.

বাংলায়: এই repository-র **Releases** থেকে **MarinAI.apk** ডাউনলোড করে ফোনে খুলুন। "Install unknown apps" অনুমতি চাইলে দিন।

## First-time setup / প্রথমবার সেটআপ

Marin's brain is **Claude** (Anthropic's AI), so the app needs your own Claude API key:

1. Go to <https://console.anthropic.com>, make an account, add a little credit (Billing), and create an API key (Settings → API keys).
2. In the app tap ⚙️ **Settings** → paste the key → write your name → **Save**.
3. Optional: in Settings → Voice, try each Bangla and English voice with **Test** and pick the one you like. Move the **Pitch** slider for a sweeter voice.
   If there's no Bangla voice, tap **Download more voices** and install *Bangla (Bangladesh)* in Google Text-to-Speech.

## How to use / ব্যবহার

| Button | What it does |
|---|---|
| 🎤 (pink button) | Speak to Marin. She replies in text and voice. |
| **বাং / EN** | Which language the microphone listens for. Tap to switch. |
| ✈️ Send | Appears when you type a message. |
| ⏹ Stop | Stops her talking. |
| Tap any Marin message | Hear it again. |
| ❤️ (top) | **Memories** — what Marin remembers about you. Teach her new facts, or delete ones you don't want. |
| Hands-free talk | In Settings. After she finishes talking, the mic opens again so you can talk like a phone call. |

### Memory / স্মৃতি
- Every chat is saved on your phone, and Marin reads the recent conversation each time she answers.
- When you tell her something important (your name, likes, plans, friends…) she writes it into her long-term memory by herself. You can see, add and delete these in ❤️ Memories.
- Updating the app to a newer APK keeps all memories and chats (same signing key). Uninstalling the app deletes them.

## Costs
The app is free, but each message uses your Claude API credit. Short chats with the default model (Claude Opus 5.5) cost a fraction of a cent each. For cheaper use pick *Claude Sonnet 5.5* or *Claude Haiku 5.5* in Settings → AI model.

## For developers
- Kotlin + Jetpack Compose, minSdk 26. Claude via the official `anthropic-java` SDK.
- Voice output: Android TextToSpeech (switches Bangla/English voice per sentence). Voice input: Android speech recognizer (bn-BD / en-US).
- Build: `./gradlew assembleRelease` (or let GitHub Actions build it — see `.github/workflows/build-apk.yml`).
- Character pictures are the user's own images and are for **personal use only** — Marin Kitagawa is a copyrighted character, so don't publish this app on the Play Store.
