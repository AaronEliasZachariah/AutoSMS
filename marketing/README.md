# AutoSMS content library
- Batches: work/social-v1 (funny/relatable, captions.txt), work/social-v2 (business UGC, captions.txt, in production 16 Dec), work/ads-v2 (ad creative, images + 3 videos).
- Prompts that made each batch: work/claude-prompts/social-shorts-v1.md, social-v2-business-ugc.md, ads-creative-v2.md.
- Queue + post log: notes/content-queue.csv (one row per video file; youtube_status queued/posted/failed, URL). Legacy log notes/social-posts.csv.
- Rule (17 Dec): business-only, no gimmicks; social-v1 dropped. Post in captions.txt order; alt hooks go last.

## Layout (repo: marketing/)
- social-v1/ funny Shorts batch (out/*.mp4, alt hooks, captions.txt, _build render scripts)
- social-v2/ business UGC batch
- social-v3/ professional B2B Shorts (19 Dec 2026): 8 clean screen-demo videos (clinic, invoices, rent, roster, tradie, follow-up, tutor, four-texts), captions.txt, brief prompts/social-v3.md. Business-only tone per Aaron 17 Dec.
- ads-v2/ ad creative (images + videos), not running (no paid ads for now)
- prompts/ the Claude Code briefs that produced each batch
- tracking/content-queue.csv posting queue + status per platform; tracking/social-posts.csv post log
- playbooks/ condensed marketing knowledge (from Aaron's X guides)
No in-app ads ever. Claims must match the shipped Play build.
