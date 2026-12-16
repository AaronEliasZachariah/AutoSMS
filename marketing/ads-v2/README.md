# AutoSMS ads v2

Bright indigo + white, Plus Jakarta Sans, UI rebuilt in HTML/CSS from release 1.8 (branch `release/1.8-api36`: colours, strings, layouts, "Sent to %s" notification). No Groups/{name} (1.9). No ratings, downloads, "#1" or prices. All names/numbers fictional (0400 000 0xx).

## Files (also mirrored in out/video, out/images, out/copy.txt)
| File | Length / size | Use |
|---|---|---|
| v1-birthday-9x16.mp4 | 15 s, 1080x1920 | Birthday story: hook, schedule Mum yearly (Who / When / Repeat), time jump, "Sent" over photo, end card |
| v2-business-9x16.mp4 | 15 s, 1080x1920 | Team reminder: hook, 3 recipients + weekly, "Sent automatically" over gym photo, end card |
| v3-overview-16x9.mp4 | 15 s, 1920x1080 | Overview: birthdays / reminders / rent, end card |
| v3-overview-1x1.mp4 | 15 s, 1080x1080 | Same, square |
| img-landscape-1200x628-{a,b,c}.png | <1 MB each | a birthday photo, b UI hero, c gym photo |
| img-square-1200x1200-{a,b,c}.png | ~0.5-1.1 MB | a UI hero, b birthday photo, c café photo |
| img-portrait-1200x1500-{a,b,c}.png | ~0.6-1.5 MB | a café photo, b UI hero, c birthday photo |
| copy.txt | | 5 headlines (<=30 chars), 5 descriptions (<=90 chars) |

Videos: H.264, 30 fps, silent AAC track.

## Notes / decisions
- Videos say "3 quick steps" (Who / When / Repeat), not "3 taps": the real flow takes more than 3 taps.
- Still images have no fake CTA button (Google can flag non-clickable buttons); the video end card has the plain "Get it on Google Play" button as requested.
- Photos are 928px source; upscaled 2x (Lanczos) and used at <=1.4x, so they are slightly soft at full-bleed. The notification "Sent to Mum" over the birthday photo is conceptual (photo shows the recipient).
- Notification only appears if "Notify me when sent" is on; the mockups show it on.
- Image text zones sit on a white gradient (gym/reminders included) for contrast.
- Icon: centre 288px crop of the adaptive foreground (xxxhdpi), rendered <=290px.

## Rebuild (_build/)
`prep_assets.py` (photo upscale), `common.css/js` (phone, 1.8 screens, notification, end card), `v1/v2/v3.html` (animations, pure functions of time), `img.html?s=land|sq|port&v=a|b|c`, `render_frames.js` + `make_video.sh` (Chromium frames -> ffmpeg), `make_images.sh`, `sheet.py` (contact sheets).
Chromium: puppeteer headless shell in /workspace/tools/web; missing system libs extracted rootless into /workspace/tools/libs (see `launch.js`). Fonts in /workspace/tools/fonts.
