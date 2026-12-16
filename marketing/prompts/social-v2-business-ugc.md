Make a batch of UGC-style short-form videos (TikTok / Reels / YouTube Shorts) that sell the BUSINESS case for the Android app "AutoSMS: Text Scheduler" to small business owners and people who run things: tutors, hairdressers/salons, tradies, cafe owners, sports coaches, landlords, clinic receptionists, club organisers. Goal: installs from people who text customers/clients/teams every week. The previous batch (work/social-v1) was relatable comedy for forgetful people; this one must feel like real creator UGC from a business owner, and show concrete time saved / no-shows avoided / looking professional.

Work ONLY in /workspace/projects/33b607a4-829b-4c9f-a86c-660ead599210/work/social-v2/ . Read-only: repos/AutoSMS (real UI, strings, colors), work/social-v1/_build and work/ads-v2/_build (reuse rendering pipeline, phone mockups, icon, sound design). Photoreal persona stills are in work/social-v2/assets/ (ugc-tutor, ugc-salon, ugc-tradie, ugc-coach, ugc-landlord = cafe owner). Also usable: work/ads-v2/assets/life-*.png. You may install tools in /workspace/tools. ffmpeg + Pillow available.

APP FACTS (only claim these; live build 1.8): schedule an SMS for a date and time and it sends automatically from your own phone/SIM; repeats hourly/daily/weekly/monthly/yearly/custom; several recipients per message; "sent" notification. Free, no account, no ads. Do NOT show or claim Groups, contact groups, {name}/personalised templates, bulk import, analytics, or anything else. No ratings, download counts, "#1", prices, or invented stats about the app. Fictional names, no real phone numbers, no real brands.

HONESTY: these are POV/skit-style creator videos, not testimonials. Never say or imply "I'm a real customer", "this app made me $X", or fake reviews. Frame as "POV:", "How I'd...", "Things I automate as a...", "Small business tip:", "If you run a ___, do this". Generic business outcomes are fine as tips ("fewer no-shows when clients get a reminder the day before") without claiming numbers.

UGC STYLE: native, lo-fi, creator-made, not ad-like. Formats to use:
- "Green-screen" talking-head feel: persona still with subtle Ken Burns/handheld wobble, big native-style captions (TikTok-style white text with black stroke or white rounded caption boxes), word-by-word kinetic subtitles synced to a voiceover.
- Voiceover: generate natural-ish TTS if any offline/free engine is installable (e.g. piper with an English voice; check licence is OK for commercial use). If no decent TTS is possible, do caption-only with on-screen text and sound design. No robotic espeak.
- Screen-recording style: phone mockup showing the real AutoSMS flow (Add schedule, pick contacts, time, repeat weekly, Save, later "Sent ✓" notification), with a finger-tap cursor, zooms on key taps.
- "Notes app list" format: "3 texts my phone sends for me every week as a tutor" etc.
- Before/after split: Sunday night manually texting 20 clients vs set once.
Hook in first second ("If you run a salon and you're still texting reminders by hand..."). 1080x1920 H.264, 12-30 s, safe zones (avoid bottom 20%, right 15%). Original synthesized sound only, no copyrighted music. End card 1.5-2 s: icon + "AutoSMS – texts that send themselves" + "Free on Google Play · No ads".

MAKE AT LEAST 8, e.g.:
1. Tutor: "POV: you tutor 12 students and never text a lesson reminder again" (weekly repeat, multi-recipient).
2. Salon: "Hairdressers, stop losing Saturdays to no-shows" (reminder the day before).
3. Tradie: "Tradie tip: send the 'running 10 min late / on my way tomorrow 8am' text the night before".
4. Coach: "How I get 15 kids to training without chasing parents" (weekly to several parents).
5. Cafe owner: "Things my phone texts for me before I open" (supplier order Monday, roster reminder, staff payday).
6. Landlord / property: "Rent reminder on the 1st, every month, polite and automatic".
7. Clinic/receptionist or PT: "Monday 8am check-in texts to clients, set once".
8. "Small business owners, steal this: 5 texts to schedule today" listicle.
Plus 2 alt hooks for the two strongest.

DELIVER: out/*.mp4, out/sheets/ contact sheets, captions.txt (per video: title, caption under 150 chars with 3-5 hashtags incl. #smallbusiness, suggested posting order), README.md. Keep build scripts in _build/.

QUALITY GATE: inspect contact sheets and a few full-res frames yourself. Fix cut-off/tiny text, uncanny faces, UI that doesn't match the real app, dead frames, wrong claims. Iterate at least twice. It must look like a creator posted it, not a corporate ad.
