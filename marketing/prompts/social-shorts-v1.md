Make a batch of FUNNY, scroll-stopping short-form videos for TikTok, Instagram Reels and YouTube Shorts that all lead back to the Android app "AutoSMS: Text Scheduler". Goal: views and installs. Think meme-native, not ads: relatable comedy about forgetting things, punchy animation, kinetic captions, a twist, then a quick soft plug at the end.

Work ONLY in /workspace/projects/33b607a4-829b-4c9f-a86c-660ead599210/work/social-v1/ (create it). Read-only access to repos/AutoSMS and work/ads-v2/ (reuse its phone/UI mockup HTML, fonts, icon and build scripts in work/ads-v2/_build/ as a starting point). You may install tools into /workspace/tools (headless Chromium via playwright/puppeteer, fonts). Proxy at /workspace/tools/fwdproxy.py if downloads fail. ffmpeg and Pillow available.

APP FACTS (only claim these; live build 1.8): schedule an SMS for a date and time and it sends automatically from your own phone/SIM; repeats hourly/daily/weekly/monthly/yearly/custom; several recipients per message; "sent" notification. Free, no account, no ads. Do NOT show or claim Groups or {name} templates. No ratings, download counts, "#1", or prices. Fictional names only, no real phone numbers.

CONTENT RULES: funny and a bit cheeky is great; keep it platform-safe (no nudity, slurs, graphic content, or real people/brands) so the accounts don't get banned or age-restricted.

STYLE: original animation drawn in HTML/CSS/SVG and rendered frame by frame with headless Chromium at 30 fps. Simple expressive cartoon characters (blob or flat-vector people with big eyes and eyebrows, squash-and-stretch), bold meme captions (white with black outline, Impact-free: use a heavy modern sans), chat bubbles, phone screens, fast cuts, zoom punches, screen shake, emoji bursts, freeze-frame "record scratch" moments with on-screen text. Hook in the first second. 1080x1920, H.264, 7–20 s each. Keep captions inside the safe zone (avoid bottom 20% and right 15% where platform UI sits). Add an original simple sound design track synthesised with ffmpeg (whooshes, pops, boing, record scratch, ding for "Sent ✓"); no copyrighted music. Every video ends with a 1.5–2 s tag: app icon + "AutoSMS – texts that send themselves" + "Free on Google Play".

MAKE AT LEAST 8, for example:
1. "POV: it's 11:58pm and you just remembered it's your mum's birthday" – panic sprint, phone at 1%, twist: the text already sent at 9am because past-you scheduled it. Past-you shown as a smug cool version.
2. "My brain vs my phone" – brain character juggling 47 tabs drops "Text landlord rent sent"; phone calmly sends it.
3. "Me promising I'll remember to text back" – calendar pages flying, cobwebs, skeleton still holding phone; then a scheduled reply.
4. "Goldfish memory club" – goldfish forgets mid-sentence every 3 seconds; AutoSMS sends the weekly reminder for it.
5. "The group chat when nobody reminds them about training" – chaos montage; then one scheduled text to everyone, all show up.
6. "Things I scheduled at 2am so future me doesn't suffer" – listicle with quick gags (bin night, anniversary, "drink water", rent).
7. "Anniversary speedrun (any%)" – timer, failed attempts, final run: set yearly repeat in 3 taps, world record.
8. "Expectation vs reality: being an adult" – split screen.
Also make 3 alternate hooks (first 2 s) for the two you think are strongest, as separate files.

DELIVER: out/*.mp4, a contact sheet per video (out/sheets/), and captions.txt with, per video: title, an on-platform caption under 150 chars with 3–5 relevant hashtags, and suggested posting order. README.md listing files and durations. Keep build scripts in _build/.

QUALITY GATE: look at the contact sheets yourself. Fix cut-off or tiny text, ugly or off-model characters, dead frames, awkward timing, jokes that don't land. Iterate at least twice. Make them genuinely funny, not corporate.
