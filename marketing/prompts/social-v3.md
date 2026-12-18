# social-v3 brief: professional business Shorts (8 videos)

Make 8 vertical YouTube Shorts that present the Android app "AutoSMS: Text Scheduler" to business owners the way a serious B2B software brand would: clean, credible, benefit-led. Audience: owners and managers of clinics, salons, trade businesses, tutoring services, property management, consultancies, gyms and agencies.

## Tone rule (owner's rule, overrides every playbook)
"No gimmicks. Be business-oriented... selling to business owners." Calm, confident, premium. NO funny skits, memes, "POV:" framing, jokes, fake late-night gags, crying/skull or any emojis, relatable-meme framing, shouting captions, or creator-UGC wobble. No AI-generated faces or personas. Think Stripe / Linear / Square product film: restrained typography, generous whitespace, smooth eased motion.

## Work location
Work ONLY in repos/AutoSMS/marketing/social-v3/ (create it). Output: social-v3/out/*.mp4, social-v3/out/sheets/ (contact sheets), social-v3/captions.txt, social-v3/README.md, build scripts in social-v3/_build/.
Read-only references: the app source in repos/AutoSMS (real screens, strings, colours, icon), and marketing/social-v2/_build (Puppeteer/HTML render pipeline, phone mockup, audio scripts) which you may copy and adapt. marketing/brand/ for icon/profile art. ffmpeg + Pillow available; tools may be installed under /workspace/tools.

## App facts (claim ONLY these; live Play build is 1.8)
- Schedule an SMS for a set date and time; it sends automatically from the user's own phone and SIM.
- Repeats: daily, weekly, monthly, yearly.
- Several recipients per scheduled message.
- A notification confirms when a message was sent.
- Free on Google Play. No account needed.
Do NOT show or claim Groups, contact groups, saved groups, {name} or personalised templates, bulk import, analytics, AI, integrations, or anything else. No testimonials, quotes from "customers", ratings, download counts, "#1", prices, percentages or invented stats. Generic outcomes stated as plain logic are fine ("A reminder the day before gives clients time to confirm or reschedule"). Fictional names only, no real phone numbers (use 04xx xxx xxx style masked), no real brands.

## Format for every video
- 1080x1920, H.264 + AAC, 30 fps, 15-40 s.
- Structure: 0-2 s clear business problem statement (short headline, no product name in the hook); 2-6 s the cost of the problem in one plain line; then a clean screen-recording-style demo of the REAL AutoSMS flow inside a phone mockup (new schedule, recipients, message text, date/time, repeat, save; then the "sent" notification), with a subtle tap indicator and gentle zooms on the key control; 1-2 benefit lines; end card 2 s.
- End card: app icon, "AutoSMS", "Free on Google Play". Nothing else busy.
- Captions: one caption block on screen at a time, never overlapping each other or the phone UI, never cut off. Keep text inside safe zones (top 10%, bottom 20%, right 15% clear). Minimum 48 px text, max 2 lines per caption, high contrast.
- Audio: calm, original synthesized ambient bed/soft UI clicks only, no copyrighted music. Voiceover only if it sounds natural and calm (social-v2/_build/tts.py may help); otherwise caption-only.
- UI in the mockup must match the real app screens/strings/colours in repos/AutoSMS.

## The 8 videos (file names)
1. v3-01-clinic-noshows: Clinic / allied health: appointment reminder the day before to reduce missed appointments.
2. v3-02-invoice-reminders: Consultants / agencies: polite payment reminder scheduled for the due date, monthly repeat.
3. v3-03-rent-monthly: Property managers: rent due reminder on the 1st, monthly repeat, several tenants as recipients.
4. v3-04-staff-roster: Gym / cafe / salon managers: weekly roster reminder to several staff every Sunday 6 pm, weekly repeat.
5. v3-05-tradie-confirm: Trade business: next-day job confirmation text sent the evening before at a set time.
6. v3-06-client-followup: Salons / PTs: recurring client follow-up ("time to rebook") scheduled weekly or monthly.
7. v3-07-tutor-weekly: Tutoring business: weekly lesson reminder to several families, weekly repeat, sent notification.
8. v3-08-four-texts: "Four messages every business should schedule" (appointment reminder, payment reminder, roster, annual renewal with yearly repeat), clean numbered layout.

## Deliverables
- captions.txt: per video: file, professional title (no emojis, no clickbait), one caption line under 150 chars, 2-3 business hashtags (e.g. #smallbusiness #clinicmanagement #propertymanagement), and a suggested posting order list at the end.
- README.md: what each video is, length, how to re-render.

## Quality gate (do it yourself before finishing)
Render contact sheets and inspect several full-res frames per video. Fix: overlapping or cut-off text, text over the phone UI, tiny text, UI that doesn't match the real app, dead frames, anything that feels jokey or gimmicky, any claim outside the facts above. Iterate at least twice. Do not commit; the operator commits.
