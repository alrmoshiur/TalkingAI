# Marin AI — Live talking anime companions (Android)

**Created by MRB**

Marin Kitagawa fills the screen. **You talk, she listens, thinks and answers out loud** — her lips move with every syllable of her voice. She also blinks, breathes, tilts and nods her head, blushes, smiles with happy eyes, and shows hearts or sparkles depending on her mood. She speaks **Bangla and English** and **remembers you** from one day to the next.

## Install / ইনস্টল

Download **MarinAI.apk** from this repository's Releases page (*Marin AI (latest APK)*) on your phone and open it.
If Android asks, allow "Install unknown apps". A newer APK installs over the old one and keeps all memories.

ফোনে Releases থেকে **MarinAI.apk** ডাউনলোড করে খুলুন। নতুন APK পুরোনোটার ওপর ইনস্টল করলে স্মৃতি থেকে যায়।

## Setup / সেটআপ

1. **Claude API key (required).** Make an account at <https://console.anthropic.com>, add credit (minimum $5), create a key, then paste it in ⚙️ Settings.
2. **Pick a model by price** (Settings → AI model):

   | Model | About how many replies for $5 |
   |---|---|
   | Claude Haiku 5.5 (cheapest) | 10,000+ |
   | Claude Sonnet 5.5 | 600–1,000 |
   | Claude Opus 5.5 (smartest, default) | 300–600 |

   Prompt caching is built in, so the chat history she re-reads each turn costs about a tenth of the normal price.
3. **The best Bangla voice (optional, free).** Settings → Voice → *Azure neural voice*. Microsoft's `bn-BD-NabanitaNeural` sounds the most natural, and the free (F0) tier of Azure Speech gives you 500,000 characters a month.
   - Go to portal.azure.com, create a **Speech service** with the **Free F0** pricing tier, then copy *Key 1* and the *Region* (for example `southeastasia`) into Settings.
   - Without Azure she uses the phone's voice. For that, install "Bangla (Bangladesh)" in Google Text-to-Speech (Settings → *Download more phone voices*).

## Using it / ব্যবহার

| Control | What it does |
|---|---|
| Big pink button | Tap and speak. Tap again to finish early. If you tap while Marin is talking, she stops and listens to you. |
| **বাং / EN** | The language the mic listens for. |
| ⌨️ | Type instead of speaking. |
| ⟲ | She says her last reply again. |
| CC | Turns subtitles of what she says on or off. Off by default, so you just see her. |
| ♥ | Memories: what Marin remembers about you. You can teach her new facts and delete old ones. |
| Tap Marin | She stops talking. |

**Hands-free** (on by default): once she finishes talking, the mic opens again on its own, so it feels like a phone call.

## How the animation works
- `tools/make_sprites.py` turns the character picture into a few overlays: closed eyes, happy eyes, a clean mouth area and a soft mask around the head.
- In the app, each sentence is turned into a WAV file (by the phone TTS or Azure). The app measures the loudness and the "noisiness" of the sound every 10 ms. Loudness sets how far the mouth opens; noisiness sets whether it is wide (e/s) or round (o/a). The mouth is redrawn every frame while the audio plays, so the lip-sync follows the real voice.
- Claude starts every reply with a mood tag (`[[mood: happy]]`). The mood drives her head pose, blush, eyes, particles and the voice style.

## For developers
- Kotlin + Jetpack Compose, minSdk 26. Claude is called through the official `anthropic-java` SDK.
- Build with `./gradlew assembleRelease`, or let GitHub Actions build it (`.github/workflows/build-apk.yml`) and publish the APK.
- The character pictures are the user's own images and are for **personal use only**. Marin Kitagawa is a copyrighted character, so don't publish this app on a store.

## Your own voice (free Voice Match)
Settings → 🎙️ My voices: give an MP3/audio/MP4 of your voice (or record 30 s in the app). The app
- measures your pitch, voice size (formants), tone colour, speaking speed and recording quality,
- tries the available women's and men's base voices and keeps the closest one for Bangla and for English,
- reshapes every sentence to your voice (pitch, formant shift with WSOLA, spectral EQ), checks the result's pitch and corrects the next sentence,
- all on the phone, free, nothing uploaded. "Match strength" trades similarity for clarity.
An exact copy (ElevenLabs, paid) is optional.

---
Marin AI · Created by MRB

