Aaron rejected the first ad set (work/ads/) as low quality: it was old, dim screen recordings of an outdated UI inside a generic dark template, with a silly "Don't Panic" demo message. We are about to spend A$600 on Google App install ads, so this set must look like a polished, professional app-marketing campaign (think Google Pixel / Notion / Duolingo app-store ads): bright, confident, story-led, crisp.

Work in /workspace/projects/33b607a4-829b-4c9f-a86c-660ead599210/work/ads-v2/ only. Do not touch the repo except to READ it. You may install tools into /workspace/tools (for example headless Chromium via puppeteer or playwright with npm, or Google Fonts like Inter/Manrope downloaded as files). If downloads fail, try the proxy at /workspace/tools/fwdproxy.py. ffmpeg and Pillow are available.

APP: "AutoSMS: Text Scheduler" for Android. Live build 1.8: schedule an SMS for a date and time, it sends automatically from the user's own phone/SIM; repeats hourly/daily/weekly/monthly/yearly/custom; multiple recipients per message; sent notification. Free, no account, and the app has no ads (Aaron confirmed: no in-app ads ever). Do NOT show or claim Groups or {name} templates (that is 1.9, not live yet). No ratings, no download counts, no "#1", no prices.

UI: do NOT reuse the old screen recordings. Rebuild the CURRENT app UI faithfully as clean, sharp HTML/CSS (or SVG) mockups by reading repos/AutoSMS/app/src/main/res (layouts, values/colors.xml, themes, strings) and the Kotlin screens. Fill them with realistic, relatable content: e.g. "Mum 🎂 – Happy birthday! Love you" yearly on 12 Mar 9:00 am; "Team – Reminder: shift starts 7am tomorrow" weekly; "Landlord – Rent sent for this week" weekly. Use fictional names only, no real phone numbers (show contact names, or obviously fake like 0400 000 000).

LIFESTYLE PHOTOS (use them): assets/life-cafe-owner.png (4:5, café owner with phone, headline space top), assets/life-birthday.png (4:5, woman laughing at a text at a birthday), assets/life-team-manager.png (16:9, gym manager with team, space on the left). Composite the phone UI mockups or notification bubbles over them.

STYLE: bright, warm, high contrast; one strong brand colour from the app icon/theme plus white; modern bold sans font (Inter/Manrope/Plus Jakarta, downloaded); big headlines readable on a phone at thumbnail size; soft shadows; smooth motion (ease-in-out, 30 fps, no janky cuts). Realistic Android phone frame (generic, no brand logos). Kinetic type. Notification "Sent ✓" moments. Every frame must look intentional.

DELIVER:
Videos (H.264, 30 fps, silent AAC track, under 30 s; render HTML animations frame-by-frame with headless Chromium, or Pillow if Chromium is impossible):
 1. v1-birthday-9x16.mp4 (1080x1920, ~15 s): hook "You forgot their birthday. Again." → schedule "Happy birthday Mum" yearly in 3 taps → time jump → "Sent ✓" notification over the birthday photo → end card.
 2. v2-business-9x16.mp4 (1080x1920, ~15 s): hook "Texting your team the same reminder every week?" → set it once, repeat weekly, multiple recipients → "Sent automatically ✓" → end card.
 3. v3-overview-16x9.mp4 (1920x1080, ~15 s) and v3-overview-1x1.mp4 (1080x1080): "Schedule texts. Forget the rest." three quick use cases (birthdays, reminders, rent/bills) → end card.
 End card everywhere: app icon (repo mipmap/adaptive icon; it is only 192 px so render it max ~220 px or rebuild it as vector if it is simple), "AutoSMS", "Schedule texts that send themselves", "Free · No ads · No account", "Get it on Google Play" as a plain button (not Google's badge art).
Images (PNG, < 5 MB, 3 headline variants each so Google can rotate):
 - img-landscape-1200x628-{a,b,c}.png, img-square-1200x1200-{a,b,c}.png, img-portrait-1200x1500-{a,b,c}.png. Mix lifestyle-photo compositions and clean UI-hero compositions. Headlines from: "Never forget a birthday text again", "Set it once. It sends itself.", "Schedule texts that send themselves", "Weekly reminders on autopilot".
Also write copy.txt: 5 headlines ≤30 chars and 5 descriptions ≤90 chars for the Google Ads App campaign, matching the claims above.

QUALITY GATE: after rendering, build contact sheets (several frames per video, all images) and look at them yourself. Reject and fix anything with cut-off text, low-res/blurry elements, misaligned UI, empty-looking areas, or text too small to read on a phone. Iterate at least twice. Finish with README.md listing files, durations, and what each is for. Keep build scripts in _build/.
