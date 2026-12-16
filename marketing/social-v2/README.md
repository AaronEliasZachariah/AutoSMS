# AutoSMS social batch v2: business UGC shorts

8 creator-style POV/skit videos (plus 2 alt-hook files) for small-business owners. 1080x1920, 30 fps, H.264 + AAC, ~20-29 s each.
Every video ends with a 1.9 s end card: icon + "AutoSMS – texts that send themselves" + "Free on Google Play · No ads". The app name appears only on the end card, never in the on-screen hook or the voiceover.

| File | Format | Persona / visual |
|---|---|---|
| out/v1-tutor.mp4 | talking head, then hidden-feature reveal (repeat weekly, several recipients) | tutor |
| out/v2-salon.mp4 | feature reveal: schedule the day-before reminder | salon owner |
| out/v3-tradie.mp4 | feature reveal: night-before "on my way" text for 7am | tradie |
| out/v4-coach.mp4 | before/after split (Sunday-night chaos vs set once) + weekly repeat | sports coach |
| out/v5-cafe.mp4 | notes-app list ("things my phone texts for me") + real list screen | cafe owner |
| out/v6-landlord.mp4 | the drama-style story (awkward rent text, labelled "POV skit") + monthly repeat | chat screens |
| out/v7-pt.mp4 | screen-recording style, Monday 8am check-in, weekly | gym trainer photo |
| out/v8-list.mp4 | listicle, 5 texts to schedule | notes list + real list screen |
| out/alt/v2-salon-hook-b.mp4, out/alt/v1-tutor-hook-b.mp4 | alternate hook (different on-screen text and first spoken line) | |

Contact sheets: out/sheets/. Captions, hashtags and posting order: captions.txt.

## How they're made
- **Voiceover:** Piper TTS (installed in /workspace/tools/tts). Voices used are licence-safe for commercial use: `joe` (CC0), `kristin` (public domain), `bryce` (public domain), `john` (public domain). NC-licensed voices (ryan, hfc_*) were deliberately not used. Piper itself is MIT. Word timings are estimated per phrase, so the kinetic captions track the voice approximately.
- **Visuals:** HTML/CSS rendered frame by frame in headless Chromium (`_build/render.js`), reusing the real 1.8 UI mockups from work/ads-v2 (`common.js/css`). Persona stills come from social-v2/assets and are given a slow zoom plus handheld wobble.
- **Sound:** synthesized SFX and a quiet bed (numpy, `_build/audio2.py`, reuses social-v1 synth), ducked under the voice. No samples or copyrighted music.
- Rebuild one video: `_build/make.sh <page> [a|b]`. Several: `_build/runall.sh v3-tradie v4-coach ...`. Scripts: `_build/scripts.py`. Kit: `_build/ugc.js`, `ugc.css`. Contact sheets: `_build/vsheet.sh`.

## Honesty / claims
Skit/POV tips, not testimonials. Only build-1.8 facts are claimed: scheduled SMS from your own SIM, repeat options, several recipients, "Sent" notification, free / no account / no ads. No stats, ratings or prices. Names and numbers are fictional (0400 000 xxx). Generic outcomes ("reminder the day before") only.

## QA log and known limits
- Pass 1 (v1/v2 sheets): fixed a CSS class clash that put white pills behind captions, tight word spacing, a phone scene that cut off before the post-Save result, and caption overlap.
- Pass 2 (v3-v8 sheets): fixed invisible chat bubbles (v6), the arrow pointing at the wrong toggle while scrolling (v1/v6 fixed in code), caption over the Sent pill in the split screen (v4), hook box lingering into the notes scene (v5), a "free · no account" tag colliding with a caption (v8), small notes text, and "every second Friday" (not shown in the UI) became "every Friday".
- **v1-tutor and v2-salon main files were rendered before the later fixes** (the voiceover read "p.m." as "p. m." and split the caption; the arrow could point at the wrong toggle briefly). Re-render them with `_build/runall.sh v1-tutor v2-salon` to pick up the fixes; the alt-hook files already include them, so their spoken text differs slightly from the un-re-rendered mains.
- TTS is a clear but synthetic voice. Piper voices were not auditioned by ear in this environment (no audio playback), only checked for duration and levels.
- Personas are AI-generated photoreal stills; hands and phones were not edited. Check faces once more before posting if your platform flags synthetic people.
