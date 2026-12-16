# AutoSMS social batch v1 (vertical shorts)

8 meme-style videos + 6 alternate-hook files, 1080x1920, 30 fps, H.264 + AAC, 15–17 s. Original HTML/CSS/SVG animation rendered frame by frame with headless Chromium; sound design (whooshes, pops, boing, record scratch, "Sent" ding, tiny music bed) synthesised in numpy — no samples, no copyrighted music.
Every video ends with a 1.9 s tag card: app icon + "AutoSMS – texts that send themselves" + "Free on Google Play". Only app facts for build 1.8 are claimed (schedule SMS, sends from your own SIM, repeats incl. yearly/weekly, several recipients, "Sent" notification, free / no account / no ads). Fictional names only.

| File | Duration | Notes |
|---|---|---|
| out/p01-birthday.mp4 | 17.0 s | 11:58pm panic, record scratch, past-you twist |
| out/p02-brain-vs-phone.mp4 | 15.0 s | brain drops "text landlord", phone already sent it |
| out/p03-reply-later.mp4 | 17.0 s | calendar pages, skeleton on read, scheduled reply |
| out/p04-goldfish.mp4 | 15.2 s | 3-second memory, weekly reminder, meeting #52 |
| out/p05-training.mp4 | 15.6 s | group-chat chaos, one text to several recipients |
| out/p06-2am-list.mp4 | 17.1 s | five 2am schedules listicle |
| out/p07-speedrun.mp4 | 16.6 s | anniversary speedrun, yearly repeat in 3 taps (the repeat setting only) |
| out/p08-expectation.mp4 | 16.4 s | split-screen, towel callback |
| out/alt/p01-birthday-hook-{b,c,d}.mp4 | 17.0 s | alternate first 2 s, rest identical to p01 |
| out/alt/p03-reply-later-hook-{b,c,d}.mp4 | 17.0 s | alternate first 2.4 s, rest identical to p03 |

Contact sheets: out/sheets/<name>.png (a frame every 0.5 s). Captions, hashtags and posting order: captions.txt.

## Rebuild
`_build/make.sh <page-name> [hook-letter] [hook-frames]` renders `_build/<page-name>.html` -> out/ (needs /workspace/tools puppeteer, numpy in /workspace/tools/pylib, ffmpeg). `_build/sk.js` / `sk.css` = shared kit (scenes, camera shake/punch, kinetic captions, blob characters, freeze/record-scratch, end tag); `common.js`/`common.css`/`img/icon.png` are reused from work/ads-v2 (phone + 1.8 UI mockups). `audio.py` = sound synth, `vsheet.sh` = contact sheets.

## QA log
Three review passes on contact sheets. Fixed: caption markup/stroke bugs, 3-line captions colliding with props (goldfish, speedrun, training), sleeping-character scene that was unreadable, frozen record-scratch frame rendering black, dead purple frames after the phone scene (p03), black gap before the end tag (p06), overlapping speech bubbles, Mum-hook clock overlapping caption.
Known limits: p07's timer gag "365d" is a joke, not an app feature; sound is deliberately simple/synthetic; audio levels not loudness-normalised across files (mean ≈ -14 dB on p01), so normalise in the posting tool if desired.
