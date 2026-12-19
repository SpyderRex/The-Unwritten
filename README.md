# The Unwritten

A native Android AI role-playing game written in Kotlin with Jetpack Compose, powered by OpenRouter's free models.

You wake up as a character inside an unfinished novel. Three AI voices share the book with you, each played by a different free model:

- **The Narrator** writes the world and reacts to everything you do.
- **The Editor** is a rival author who thinks you're a mistake and writes cruel revisions in the margins. Accept them, or spend Ink to strike them out.
- **The Archivist** keeps the story's memory and writes your epilogue if you fall.

Find the seven Lost Pages to write your own ending. You lose if Ink (your life) or Coherence (your sanity) hits 0.

## Getting the APK

Every push to `main` builds a new APK. Open the **Actions** tab, open the latest green run, and download **the-unwritten-apk** under Artifacts. Unzip it and install `TheUnwritten.apk`.

Every build is signed with the same key (`app/unwritten.keystore`), so each new APK installs over the last one and your saved story stays. This key is only for sideloading. Make a private key before publishing on Google Play.

## First run

The app opens on Settings. Paste your OpenRouter key, tap **Save key**, then **Test key**, then **Refresh free models**. Gemma and Nemotron models are skipped.

## Calls and failures

- A normal turn uses 1 call. The Editor and the Archivist occasionally add 1 more.
- The daily counter (default 1000, set in Settings) resets at midnight UTC, the same time OpenRouter resets free limits.
- If a model is rate-limited, overloaded, renamed, slow, or replies in the wrong format, the next voice's model takes over. A turn tries at most 4 models.
- A bad key, a used-up daily quota, or no connection stops the turn with a clear message and **Try again**. Nothing in the story changes until a turn succeeds. **Cancel** stops a slow turn.
- The game saves after every turn and keeps a backup of the previous save.

## Code map

- `data/OpenRouter.kt` holds the API client, model discovery, fallbacks, error handling and the daily counter.
- `game/` holds the rules (`Engine.kt`), saved state (`State.kt`) and prompts (`Prompts.kt`).
- `ui/` holds the ViewModel and the Compose screens.
