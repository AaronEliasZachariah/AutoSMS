# social-v3: professional business Shorts (8 videos)

Calm, benefit-led product films for business owners. 1080x1920, 30 fps, H.264 + AAC, caption-only (no voiceover), original synthesized ambient bed and soft UI sounds. Structure: problem headline, cost line, phone demo of the real 1.8 flow (schedule, recipients, message, date/time, repeat, save, sent notification), two benefit lines, 2.4 s end card (icon, "AutoSMS", "Free on Google Play").

| File | Audience / content |
|---|---|
| out/v3-01-clinic-noshows.mp4 | Clinics: reminder the day before |
| out/v3-02-invoice-reminders.mp4 | Consultants/agencies: due-date payment reminder, monthly |
| out/v3-03-rent-monthly.mp4 | Property managers: rent on the 1st, several tenants, monthly |
| out/v3-04-staff-roster.mp4 | Gym/cafe/salon: Sunday 6 pm roster, several staff, weekly |
| out/v3-05-tradie-confirm.mp4 | Trades: evening-before job confirmation |
| out/v3-06-client-followup.mp4 | Salons/PTs: monthly rebook follow-up |
| out/v3-07-tutor-weekly.mp4 | Tutors: weekly lesson reminder, several families |
| out/v3-08-four-texts.mp4 | Numbered list of four texts, demo of yearly renewal |

Durations: see `ffprobe` (all 15-40 s). Contact sheets: out/sheets/. Captions, hashtags, posting order: captions.txt.

## Re-render
Needs node + puppeteer (/workspace/tools/web), headless shell (`/workspace/tools/web/node_modules/.bin/puppeteer browsers install chrome-headless-shell`), ffmpeg, numpy.
- One video: `_build/make.sh 03` (ids 01-08). All: `for i in 01 02 03 04 05 06 07 08; do _build/make.sh $i; done` (about 1 min each).
- Content/text: `_build/data.js`. Timeline/layout: `_build/v3.js`, `v3.css`. Phone UI: `common.js/css` (copied from social-v2). Audio: `audio.py`.
- Preview frames: `node _build/shot.js 03 /tmp/x 5 12 20`; contact sheet of an mp4: `_build/qa.sh out/<file>.mp4 out.png`.

## Claims
Only: scheduled SMS from the user's own phone/SIM, daily/weekly/monthly/yearly repeats, several recipients, sent notification, free, no account. Fictional names, masked numbers (04xx xxx xxx), no stats/testimonials/emojis/faces.
