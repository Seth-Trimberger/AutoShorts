# AutoShorts

Turn a story into a narrated, captioned 1080 × 1920 MP4. The React dashboard and the Spring Boot API run on the same server. Paste stories manually, one at a time or in batches. No Reddit account or API key is required.

## Start on this Mac

Run from the project directory with Java 17, Maven, Node 22 or newer and npm installed.

```sh
./scripts/studio
```

Open [AutoShorts](http://127.0.0.1:8080). The script builds the dashboard, runs the tests, packages the app and launches it. Stop it with Ctrl+C. For a faster restart after building, use the following command.

```sh
java -jar target/scraper-0.0.1-SNAPSHOT.jar --spring.profiles.active=studio
```

The studio profile stores its own H2 database and media under `output/studio/`. It leaves the PostgreSQL archive separate. Keep this directory private and back it up with the application stopped. Run one app instance per library. Local access defaults to loopback. Set a strong `STUDIO_PASSWORD` to require HTTP Basic authentication with username `studio`. Use a TLS reverse proxy if serving beyond localhost.

### Rendering tools

- Install FFmpeg with libass and ffprobe, for example `brew install ffmpeg-full`. The application detects Homebrew's Apple Silicon ffmpeg-full. Override with `FFMPEG_PATH` if needed.
- Install `edge-tts` and `openai-whisper` in the active Python environment. Use `python3 -m pip install --upgrade 'edge-tts>=7.3.1' openai-whisper`. The commands must be on PATH or configured with `EDGE_TTS_COMMAND` and `WHISPER_COMMAND`.
- Edge TTS sends the narration text to an online speech service. Whisper downloads its base model on first use and transcribes locally. The dashboard can run without those tools, but rendering needs them.
- Three original animated landscapes are included. Regenerate them with `node scripts/scenes.mjs` in a checkout without the generated MP4s. The generator refuses to overwrite files. The local color-bar fixture `test_video.mp4` is excluded from background selection.
- The [gameplay source notes](assets/backgrounds/gameplay-sources.md) cover the two silent local clips. Subway Surfers is eligible for random selection. Minecraft Parkour is manual only while its licensing remains unconfirmed. Each rendered video carries the selected gameplay credit in its description or caption, including manual plans and ZIP exports. Use **Copy credit for a comment** or `comment.txt` to post a comment yourself. No extra account permissions are needed.

### Compare narrators

In **Create a short → Narrator**, choose a voice and click **Preview**. Every narrator reads the same two-sentence scene. Listen for whether the first sentence is clear on phone speakers and the second sounds like a reveal. **Settings → Render defaults** saves a choice for future stories. Previous explicit selections still work.

| Narrator | Try it for | Provider |
| --- | --- | --- |
| Andrew (default) | Conversational first-person stories | Edge |
| Ava | Lighter, personal stories | Edge |
| Adam | A direct, dramatic opening | ElevenLabs |
| Sawyer | Suspense and slow reveals | ElevenLabs |
| Jade | Fast-moving social drama | ElevenLabs |
| Maisie | Everyday dilemmas and dialogue | ElevenLabs |

**Random Edge narrator** rotates only Andrew and Ava by default. All narrators use the same pause trimming and loudness adjustment before Whisper runs. Titles starting with AITA, AITAH, WIBTA, WIBTAH or AIO open as spoken questions in the audio and captions. For example, “AITA for leaving?” becomes “Am I in the wrong for leaving?” The saved title and body stay intact.

#### ElevenLabs Starter

1. [Create an API key](https://elevenlabs.io/app/developers/api-keys) in the workspace with your Starter plan. Leave **Restrict Key** on. Select **Text to Speech → Access** and optionally **Administration → User → Access** to check usage. To cap AutoShorts at the regular Starter allowance, enter 30,000 under **Per credit refresh period**.
2. In [local Studio settings](http://127.0.0.1:8080/#elevenlabs), paste the key under **ElevenLabs** and click **Save key**. On a Mac with the packaged app in `output/studio/AutoShorts.jar`, double-click `AutoShorts.command` to open this page. Studio stores the key in the owner-only plaintext file `output/studio/private/accounts.properties`, which Git ignores. **Remove local key** deletes the local copy. Revoke keys separately at ElevenLabs.
3. **Check plan and usage** reads the account totals without generating speech. Saving the key alone does not verify it or change your subscription.
4. Choose **Adam**, **Sawyer**, **Jade** or **Maisie** under **Render defaults**. Try **Preview** and choose **Save settings** to use that voice for future stories, including scheduled renders. For one story only, select the narrator in **Create a short**. If needed, add the voice to **My Voices** in ElevenLabs.

The first preview of each voice uses credits for a short, fixed sample. Each new ElevenLabs narration sends the script to the provider and uses credits. Studio keeps paid previews and the latest narration and subtitles per story across restarts. Switching narrators, deleting audio or interrupting generation can lead to another charge on the next render.

**Render again** selects the voice heard in a completed video, including a randomly selected narrator. Check the notice beside **Generate short** before rendering. Changing the background, crop, caption color, font size or margin reuses matching narration and subtitle timing. The cache verifies both files with SHA-256 checksums. An older render without a matching cache record may need one fresh generation.

Both ElevenLabs and Edge use the same automatic captioning pipeline. Whisper times the final processed MP3, and script-aligned captions preserve the narration wording. A different recording or script gets new timing. Changing the Whisper model or caption splitting rules rebuilds subtitles independently. Missing or damaged captions can be rebuilt without requesting the narration again.

For the CLI or a remote server, set `ELEVENLABS_API_KEY` before launch. This overrides the local key. With Docker Compose, use the ignored `.env` file and recreate the app container. Keep keys out of Git and client-side code.

The presets use Multilingual v2 with small speed increases of 3–7%. Long stories are split near sentence boundaries and joined before caption timing. [ElevenLabs lists popular voices](https://elevenlabs.io/docs/help-center/product/voices/voice-library/what-voices-are-popular-on-tik-tok-you-tube-and-social-media) and [recommends Sawyer, Jade and Maisie](https://elevenlabs.io/docs/help-center/product/voices/my-voices/what-are-default-voices) as successors to Brian, Jessica and Matilda. The Adam preset uses the [reported reissue ID](https://voicesmiths.com/en/elevenlabs-default-voices). Override `ELEVENLABS_ADAM_ID` if your account lists a different Adam ID.

## Make a short

1. In **Create**, paste the title on the first line and the body below it. A copied Reddit page including the heading and vote controls also works. Use only material you have permission to adapt and share.
2. Preview a narrator and choose a background. The defaults are Andrew and a random background. Upload a trusted MP4, MOV or WebM up to 500 MB. Open **Caption style** to adjust size, position and color. The preview is approximate.
3. Each story produces one MP4 for the full duration of the narration. Shorter backgrounds loop. Old duration settings are ignored. If a story was split in an older version, choose **Render again** in **Queue** to create a full video before sharing.
4. Select **Generate short**. Follow progress in **Queue**. A duplicate paste reuses the existing story. To change its voice or styling, choose **Render again**. A failed replacement preserves the previous video.
5. In **Library**, open a short, then download or review it for publishing.

The scheduler checks manual jobs every few seconds. It retries failed Edge renders after one and two minutes, up to three total attempts. Interrupted Edge renders are requeued on startup. ElevenLabs renders require a manual retry to avoid spending more credits. Cancel pending or running renders in **Queue**. Pasted stories have no minimum length. They render independently of the import schedule and publishing permissions.

Cancel planned posts first. Deleting a story removes the current export and working audio and subtitles. It does not remove publication history or remote posts. **Clean old renders** permanently removes unreferenced, app-generated video folders older than 24 hours. It leaves legacy loose MP4s and backgrounds alone.

## Plan and export

In **Create → Batch**, paste up to 25 stories with a title on the first line of each. Put `---` on its own line between stories. All drafts are checked before queuing. Duplicate text reuses the saved entry.

In **Library**, open a video, select **Manual & export** if direct publishing is enabled, then choose TikTok, Instagram or YouTube. AutoShorts suggests editable titles, descriptions and platform hashtags from the story text using local rules. **Export ZIP** downloads the full MP4 plus title.txt and caption.txt. Copy the caption to post in the platform's own app. **Mark as posted** records a manual post. A date and time adds a manual plan to the publishing calendar instead. Manual plans stay local, including when overdue. Select an entry in **Publishing** to review the saved text, mark it posted or cancel. Undo only affects local tracking.

## Connect providers

The local studio includes [account setup](http://127.0.0.1:8080/#accounts). Use the exact loopback address in your regular browser. The Story Minute uses [YouTube](https://www.youtube.com/@TheStoryMinuteDaily) and [Instagram](https://www.instagram.com/thestoryminutedaily/) under the handle @TheStoryMinuteDaily.

1. For YouTube, sign in to the Google account that owns your dedicated channel. Create a [Personal mode Desktop client](https://support.google.com/cloud/answer/15544987?hl=en). Only that account can authorize the client, and Personal mode is permanent for that project. Keep Google's creation dialog open until you have imported the credentials. Google only shows the full secret once. Enable [YouTube Data API v3](https://console.cloud.google.com/apis/library/youtube.googleapis.com) on that project. In **Publishing → YouTube → Set up**, select the Desktop OAuth JSON file or choose **Enter client details manually** to use the client ID and secret directly. Keep any downloaded file private and outside the repository. Grant upload and read-only channel access to confirm the channel identity. Check the connected channel label.
2. For Instagram, use a professional Creator or Business profile. Open **Publishing → Instagram → Set up**. Enter the username and access token. For Unified Login, also enter the numeric Instagram account ID shown beside the username in Meta. Studio verifies the profile before saving. This does not send a test video.
3. The loopback studio saves credentials in the Git-ignored file `output/studio/private/accounts.properties` with owner-only permissions. It is plaintext. Keep backups private. **Disconnect** removes local credentials only. Revoke provider access separately and remove any environment overrides if needed.
4. For this Mac, the Studio profile reads `output/studio/private/publishing.properties` at startup. Set `PUBLISHING_ENABLED=true` there to enable direct posting or use `false` to disable it, then restart. The file is local and outside Git. An explicit command-line or environment setting takes precedence. Other installations default to off.

In **Library → Review & publish**, **Publish directly** includes all enabled accounts that still need this video. Review the YouTube title, description, visibility and audience alongside the Instagram caption. YouTube defaults to public. Choose private or unlisted before approval if needed. Instagram Reels are public. Leave the time blank to send now or choose one future time for all uploads. Check the rights and approval box once and submit. **Publishing** shows progress for each account separately. Use **Manual & export** for TikTok on this Mac or to prepare a file without sending it.

### Instagram setup and renewal

In [Meta developer apps](https://developers.facebook.com/apps/), open AutoShorts and choose **Instagram API → API setup with Unified login**. The Story Minute uses the **AutoShorts Reels** configuration with a 60-day system-user token. The only required asset is the Instagram account. The two permissions are `instagram_basic` and `instagram_content_publish`. For a new tester, accept the invitation in [Instagram’s Apps and websites settings](https://www.instagram.com/accounts/manage_access/) first.

Under **Generate access tokens**, use the row for the intended Instagram username. Copy the Instagram account ID from that row and generate a token. Keep the one-time token window open until Studio shows the verified handle. For renewal, use **Disconnect** on Instagram in Studio, then **Set up** with the replacement token and the same account ID. Never paste a token into chat or a tracked file.

For older apps with Instagram Login, leave the account ID field blank in Studio. This path uses `instagram_business_basic` and `instagram_business_content_publish` and gets the ID from the profile response.

### Server configuration

Keep credentials out of chat, Git and the frontend. For local Java, set environment variables in the launching shell or a secret manager. Docker Compose reads a local `.env` copied from [.env.example](.env.example). Restart after changing the environment. Server environment indicators show whether credentials are present.

| Integration | What to supply |
|---|---|
| Reddit (optional, off by default) | Enable only with `REDDIT_IMPORTS_ENABLED=true`. Obtain [Reddit API approval](https://support.reddithelp.com/hc/en-us/articles/42728983564564-Responsible-Builder-Policy) for the intended use. Set an identifying `REDDIT_USER_AGENT` and an OAuth read token in `REDDIT_TOKEN`. For renewable access use `REDDIT_CLIENT_ID`, `REDDIT_CLIENT_SECRET` and `REDDIT_REFRESH_TOKEN`. See the [OAuth flow](https://github.com/reddit-archive/reddit/wiki/OAuth2). |
| YouTube | Enable the [YouTube Data API upload method](https://developers.google.com/youtube/v3/docs/videos/insert) and authorize `youtube.upload`. Set `YOUTUBE_TOKEN` or `YOUTUBE_CLIENT_ID`, `YOUTUBE_CLIENT_SECRET` and `YOUTUBE_REFRESH_TOKEN`. Choose audience and visibility for each video. The default is private. |
| Instagram | Set `INSTAGRAM_USER_ID` and `INSTAGRAM_TOKEN`. Use `INSTAGRAM_LOGIN=UNIFIED` for a system-user token and [Instagram account ID](https://developers.facebook.com/docs/graph-api/reference/shadow-ig-user) on graph.facebook.com. The default `INSTAGRAM_LOGIN=INSTAGRAM` uses [Instagram Login](https://developers.facebook.com/docs/instagram/platform/instagram-api/changelog/) on graph.instagram.com. The uploader creates a Reels container, transfers video, checks processing, then calls [media_publish](https://developers.facebook.com/docs/graph-api/reference/shadow-ig-user/media_publish). Override `INSTAGRAM_VERSION` if required by your app. |
| TikTok | Authorize an approved [Content Posting API](https://developers.tiktok.com/docs/en/content-posting-api-overview) client with Direct Post and `video.publish`. Set `TIKTOK_TOKEN`. Unaudited direct posts are restricted to private viewing. Review [TikTok's sharing guidelines](https://developers.tiktok.com/docs/en/content-sharing-guidelines) before applying. TikTok excludes internal-only account uploaders and arbitrary reposting tools from its intended use. Use the library download for manual posting if this is a private studio. The Direct Post connector supports non-promotional posts only. |

Manual mode skips Reddit discovery and URL imports even if Reddit credentials are present. Existing URL queue entries stay saved and inactive. Manual renewal is needed for expired Instagram and TikTok tokens and any standalone access tokens.

Publishing is off by default. Configure the intended accounts and set `PUBLISHING_ENABLED=true` to enable transfers. One approval covers the full video and editable metadata for every eligible account. Studio validates all destinations before saving the group. It starts uploads in parallel when due, with one upload at a time per platform. Platforms finish processing independently. A destination with a manual plan, scheduled transfer, open hold or completed post for this version is skipped. After checking the account and clearing a hold, reopen the video to approve just the remaining destinations. An empty schedule means send on the next worker tick. Dates use the browser's local time and are stored as UTC instants. The server must be running with valid credentials. Overdue approved jobs can run after a restart. Cancel pending jobs before switching accounts.

**Instagram uploads** use a separate H.264/AAC copy with square pixels, a capped bitrate and a constant 30 fps. Studio uses 1080 × 1920 for videos up to three minutes and 720 × 1280 for longer ones. It checks the duration and file size before transfer. The original render, narration, captions and other destinations are unchanged.

In **Publishing**, choose **Test Instagram upload** on an eligible failed Reel, then **Upload without publishing**. This sends the video and saved caption directly to Meta without a public link, automatic retries or a public post. After processing succeeds, **Publish tested Reel** requires separate confirmation and reuses that upload for up to 23 hours. **Discard draft** removes it from Studio and lets the unpublished upload expire on Instagram. If the result of a public post is uncertain, check Instagram before clearing the hold.

For normal approved uploads, `INSTAGRAM_TEMPORARY_LINK=true` in the private publishing settings lets Meta fetch a Reel using a [Cloudflare Quick Tunnel](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/). With this setting enabled, normal uploads use the link. Unpublished tests still default to direct transfer. Select **Test via temporary link** and confirm **Use link without publishing** to test the link separately. Set `CLOUDFLARED_PATH` to the installed binary and restart. The temporary server accepts only GET and HEAD for a random MP4 path. Anyone with that link can fetch the file while active. Studio closes the tunnel after processing, on failure or after eight minutes. This development service has no uptime guarantee. Leave this option off for direct transfers only.

**Automatic retries** apply to approved API uploads only. A temporary failure before publication schedules another attempt after one minute, then after two minutes, or later if the provider requests a longer delay. Studio keeps the original render, caption, visibility and approval. The next attempt is saved across restarts. **Publishing** shows its time and a **Cancel retry** button. Successful destinations, manual plans and existing holds stay untouched. After three unsuccessful attempts, **Allow new attempt** clears the failed entry so you can review it again in Library.

Studio can recreate an unpublished Instagram draft after a temporary processing failure. If the final YouTube or TikTok transfer loses its response, Studio checks the upload session or publish ID first. A possible duplicate, an interrupted in-flight transfer, or a problem requiring account review stays on **Check account**. Check the destination before clearing a hold. Clearing a hold does not upload anything.

**Submitted** means the provider accepted the upload. Open **Publishing** to check the current visibility on YouTube and get direct links to verified posts. Studio prepares a temporary copy for Reels with 128 kbps AAC audio and no MP4 edit lists. The reviewed video file stays unchanged. Final processing or public availability may take longer. Studio blocks repeat submissions of the same render to a destination. Publishing a revised video creates a separate post and preserves the earlier one. Pending or uncertain transfers must be resolved first. Check the actual account after an uncertain transfer before clearing its hold. The worker never retries ambiguous transfers automatically.

## PostgreSQL and containers

For a new Compose deployment copy `.env.example` to `.env` and set strong, distinct values for `STUDIO_PASSWORD` and `DB_PASSWORD`. For an existing database volume keep its existing credentials and back it up before upgrading. Set `TZ` to the desired time zone. Compose publishes the app and database on 127.0.0.1 only.

```sh
docker compose up --build
```

Open [the dashboard](http://127.0.0.1:8080) and sign in as `studio`. Compose persists PostgreSQL and Whisper model data in named volumes and uses the host's assets and output directories. The app requires a password when bound outside the loopback interface. Override `STUDIO_PORT` or `DB_PORT` for host port conflicts.

To use the PostgreSQL archive with Java running on the host, start only the database with `docker compose up -d db`. Set `DB_URL`, `DB_USER` and `DB_PASSWORD` in the launching shell to match the database, then run the packaged JAR **without** the studio profile. Hibernate adds the new tables and nullable fields on startup. Do not run two workers on the same database.

## CLI and development

The standard profile retains the interactive CLI. Paste a title and story together or use `render` for the next pending story, `render <id> voice <name>` for a voice override on a renderable story, `voices` to list voices and `exit` to quit. Use `AUTOSHORTS_CLI_ENABLED=false` for headless operation. Preview a copied Reddit page without accessing a database by piping its text into the following command.

```sh
java -jar target/scraper-0.0.1-SNAPSHOT.jar preview-paste
```

Run `npm ci --prefix frontend` and `npm run build --prefix frontend` before `mvn package` to include the current dashboard. For hot reload, `npm run dev --prefix frontend` proxies API calls to port 8080. Run `mvn test` for the offline test suite after dependencies are cached. Integration tests use an isolated H2 database, simulated provider responses and mocked media tools.

The API lives under `/api`. Use `GET /api/status` for the workspace, `POST /api/stories` with a JSON text field, `POST /api/stories/{id}/render` for another render and `GET /api/videos/{id}?download=true` for an export. Send `X-AutoShorts: 1` on modifying requests. Never put provider secrets in a request body.
