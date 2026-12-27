# AudioFlix

An Android library for audio-described movies and TV shows. You browse a provider's catalog, download titles for offline listening, and the app remembers where you stopped in every movie and episode.

There are four sources. [AudioVault](https://audiovault.net) is the catalog: browsing works without an account, and downloading needs an AudioVault login. Podcasts are found by name or by feed address. Google Drive covers anything shared as "Anyone with the link". Website folders cover any web server that simply lists the files in a folder. For the last three you search or paste an address and then stream or download what's there, with nothing to sign in to.

## Features

- **Browse**: AudioVault's featured titles plus recently added movies and shows, the full movie and show catalogs (they load more as you scroll), and search.
- **Podcasts**: search by name, or paste a feed address or an Apple Podcasts page. The Podcasts page also has Featured podcasts: Apple's top podcasts in your region, overall and in the categories you pick, and, if you choose a language, podcasts popular in it. A podcast opens like a folder, with its description and its episodes newest first, each with its date and length. Stream or download one episode, or the whole podcast as one title that plays oldest first. Podcasts you open are kept under "Your podcasts", and a streamed podcast's page checks for new episodes. Podcasts in the library can be checked for new episodes when the app opens or every day in the background, with a notification; new episodes of a downloaded podcast can download by themselves. Region, language, categories and checking are under Settings, Sources, Podcasts. Only secure connections are used: episodes a host serves only over plain `http://` don't play.
- **Google Drive**: open a shared folder or file link and browse its subfolders. Folders you open are kept under "Your folders". Add a folder (subfolders included) or a single file to the library to **stream** it straight from Drive or **download** it. A streamed title can be downloaded later, or a downloaded one can go back to streaming, keeping listening progress either way. Zip files can only be downloaded, not streamed.
- **Website folders**: paste the address of a folder a web server lists (the index pages of Caddy, nginx, Apache and the like), browse its subfolders, and add a folder or a single file the same way as a Drive one: stream or download, zips download-only. Addresses must be `https://`.
- **Chapters**: m4b and m4a files with chapters are split into one track per chapter, from the Nero `chpl` list or the Apple chapter track, whichever the file has. Each chapter plays as a clip of its file, so next and previous move by chapter and progress is saved per chapter.
- **Download**: runs in the background with a progress notification and resumes partial files. A notification says when a download finishes or fails. Shows arrive as a zip, which the app extracts into episodes sorted in natural order (`Episode 2` comes before `Episode 10`). Movies arrive as a single mp3. There's an optional Wi-Fi-only setting.
- **Library**: filter by movies, shows, in progress, downloads or finished. Each title shows its download state or how much you've listened.
- **Player**: plays in the background with a media notification and lock-screen and Bluetooth controls. It has back and forward buttons, previous and next episode, and speeds from 0.75x to 2x. The skip buttons move 10 s back and 30 s forward unless you change them under Settings, Playback. It moves to the next episode on its own. A sleep timer pauses after a set time of listening or at the end of the episode, fading out first; it can start over when the screen turns on, or start by itself when the screen turns off.
- **Casting**: plays on Google Cast TVs and speakers on the same Wi-Fi, from the Cast button on the player. The phone keeps the list, the progress and the controls, and passes the audio on to the device, so everything that plays on the phone can be cast. The equalizer and volume leveling only apply on the phone.
- **Progress**: the playback service saves the position of every track every 5 s, on pause, on seek and on track changes. Finished tracks and titles are marked, and you can mark them played or unplayed yourself.
- **Updates**: on start, the app checks this repository's GitHub releases. When there's a newer version it opens an update screen with the release notes of every version you're missing, then downloads the APK, checks its SHA-256 and hands it to Android's installer. The Account screen has a manual "Check for updates" button.
- **Accessibility**: built for screen-reader users. Controls have labels, headings are marked as headings, and durations are read in words. Download progress is announced, and each episode row has a TalkBack action to mark it played or unplayed.

## Building

Requirements: JDK 17+ and Android SDK platform 37.

```bash
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # parser, sorting and update tests
```

Debug builds install as `app.audioflix.debug` ("AudioFlix Dev"), so they sit next to the released app instead of clashing with its signing key. They don't check for updates on start.

## Releasing

Releases are built by GitHub Actions ([`release.yml`](.github/workflows/release.yml)) when a `v1.2.3` tag is pushed. **Every release needs release notes**: the workflow copies that version's section of [`CHANGELOG.md`](CHANGELOG.md) into the GitHub release and fails if it's empty. The in-app updater shows those notes on its update screen.

1. As you work, add lines under `## [Unreleased]` in `CHANGELOG.md` (`### Added`, `### Changed`, `### Fixed`, `### Removed`). Write them for listeners.
2. Run `scripts/release.sh 1.2.3`. It moves the Unreleased entries under `## [1.2.3] - <today>`, sets `appVersion` in `app/build.gradle.kts`, commits and tags `v1.2.3`.
3. Run `git push --follow-tags`. The workflow checks that the tag matches `appVersion`, runs the tests, builds and signs the APK, and publishes the release with `audioflix-1.2.3.apk` attached.

`versionCode` is derived from the version (`1.2.3` → `10203`), so minor and patch stay below 100.

### Signing

Updates only install over an app signed with the same key, so every release must use the same keystore. The workflow reads it from these repository secrets:

| Secret | Value |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | the `.jks` file, base64-encoded |
| `RELEASE_KEYSTORE_PASSWORD` | keystore password |
| `RELEASE_KEY_ALIAS` | key alias |
| `RELEASE_KEY_PASSWORD` | key password |

To sign a release build locally, put a `keystore.properties` file (ignored by git) in the project root with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Without it, `assembleRelease` produces an unsigned APK. Keep a backup of the keystore: if it's lost, installed copies can't be updated and everyone has to reinstall.

## Code layout

```
app/src/main/kotlin/app/audioflix/
  provider/            CatalogProvider interface: list, search, sign in, open a download
    audiovault/        AudioVault scraper (Jsoup) + provider implementation
    podcast/           Podcasts: directory search (Apple, fyyd), RSS feed parser + provider (no account or API key)
    gdrive/            Shared Google Drive folders: folder-view parser + provider (no account or API key)
    web/               Folders a web server lists: index-page parser + provider (any static file server)
  chapters/            MP4 chapter reader (Nero chpl and Apple chapter tracks), for files and HTTP byte ranges
  net/                 OkHttp client (browser UA for Cloudflare) + persistent cookie jar
  data/                Room database: LibraryItem (title + download state) and Track (per-file progress)
  download/            WorkManager DownloadWorker, zip extraction and track scanning
  player/              Media3 PlaybackService (owns progress saving) + PlayerConnection for the UI
  cast/                Google Cast: device finder, session, RemotePlayer (the list, on the phone) and FileRelay (serves the audio to the device)
  update/              GitHub Releases check, APK download and verification, PackageInstaller session
  ui/                  Compose screens: Library, Browse, Item detail, Player, Account, Update
```

### How AudioVault works

The site has no API, so the app reads its HTML (see `AudioVaultParser`):

| What | Request |
|---|---|
| Home (featured, recent) | `GET /`: `button.collapsible` + `div.content` for featured titles; `<h5>Recent Movies/Shows</h5>` followed by a table |
| Catalog | `GET /movies?page=N`, `GET /shows?page=N`: `<tbody>` rows of (ID, Name, download link); a `rel="next"` link means there's another page |
| Search | the same URLs with `&search=<query>` added |
| Sign in | `GET /login` for the `_token` CSRF field, then `POST /login` with `_token, email, password, remember=on` (Laravel) |
| Download | `GET /download/{id}`. Without a valid session the site redirects to `/login` |

Every request sends a browser User-Agent, because Cloudflare blocks unknown clients. After sign-in the app keeps only the session cookies, including the long-lived "remember me" cookie. The password is never stored.

### How Google Drive works

Shared folders are read without an account or API key:

| What | Request |
|---|---|
| Folder listing | `GET drive.google.com/embeddedfolderview?id={folderId}`: `div.flip-entry` rows. A link to `/drive/folders/` is a subfolder and `/file/d/` is a file. Folders that aren't public answer 404 |
| Download or stream | `GET drive.usercontent.google.com/download?id={fileId}&export=download&confirm=t`. `confirm=t` skips the virus-scan warning Drive shows for files over about 100 MB. Byte ranges work, so the player can seek and resume |
| Name and size | the same URL with `Range: bytes=0-0`: `Content-Disposition` and `Content-Range` |

When Drive sends an HTML page instead of the file, the app follows its "Download anyway" form once, or explains the problem (not shared, or Drive's download limit for popular files). A Drive library title is `gdrive:folder-{id}` or `gdrive:file-{id}`. Streamed tracks keep their Drive file id (`Track.remoteFileId`), and the player plays the local file when one exists, otherwise the stream.

### How website folders work

Any server that answers a folder address with a page of links to the files in it will do; nothing is assumed about which server it is.

| What | Request |
|---|---|
| Folder listing | `GET <folder address>`: every `<a href>` that stays inside the folder counts. A link ending in `/` is a subfolder, and parent, sorting (`?C=N;O=D`) and off-site links are left out. Names come from the address, not the link text, which Apache shortens |
| Download or stream | `GET <file address>`, with `Range` for resuming and seeking |
| Size | `HEAD <file address>`: `Content-Length`, so a folder download can show progress for the whole title |

A website library title is `web:dir-{id}` or `web:url-{id}`, where the id is the address itself, Base64url-encoded so it can also be a directory name on the phone (`LibraryRepository.dirName` shortens over-long ones). Only `https://` addresses are opened, since a plain `http://` download could be read or changed on the way.

### How podcasts work

No account or API key is needed anywhere:

| What | Request |
|---|---|
| Search | `GET itunes.apple.com/search?media=podcast&entity=podcast&country={phone's region}&term=…`: `collectionName`, `artistName`, `trackCount`, `feedUrl`. Apple allows about 20 requests a minute and answers 403 past that. When it fails or finds nothing, `GET api.fyyd.de/0.2/search/podcast?title=…` (`title`, `author`, `xmlURL`, `episode_count`) |
| Episodes | `GET <feed address>`: the podcast's own RSS, read with Jsoup's XML parser (`FeedParser`). Each `<item>` with an `<enclosure>` is an episode: `guid`, `title`, `content:encoded` or `description` (HTML turned into plain text), `pubDate` (RFC 822, read leniently), `itunes:duration` (seconds, `MM:SS` or `HH:MM:SS`). `itunes:new-feed-url` is followed once. Feeds over 16 MB are turned down |
| Featured | `GET itunes.apple.com/{country}/rss/toppodcasts/limit=20[/genre={id}]/json` for each chart (three at a time), then one `GET itunes.apple.com/lookup?id={ids}&entity=podcast` for their feeds. With a language chosen, `GET api.fyyd.de/0.2/feature/podcast/hot?language={code}`. Kept for three hours, or until the choices change |
| New episodes | Each whole podcast in the library has its feed read again (`LibraryRepository.refreshFolderTitles`): a streamed one gets the new tracks, and a downloaded one is queued again, which downloads only the files it doesn't have. `EpisodeChecker` runs it when the app opens (at most every six hours), or daily as a WorkManager job that posts a notification |
| Episodes, when the feed fails | `GET itunes.apple.com/lookup?id={Apple id}&entity=podcastEpisode&limit=200`, for podcasts found in Apple's search: the latest 200 episodes |
| Apple Podcasts page | `GET itunes.apple.com/lookup?id={id}` for its `feedUrl` |
| Stream, download, size | the enclosure address, with `Range` and `HEAD`, as for website files |

Podcast Index isn't used: its terms forbid putting an API key in an open-source app. A podcast library title is `podcast:feed-{id}`, with the feed address Base64url-encoded as its id. An episode is `podcast:ep-{podcast id}~{guid}`, so it still works when the host changes the audio's address; its file is found again in the feed when it's added. Tracks keep the audio address as `Track.remoteFileId`, and know their length from the feed before they're played (`RemoteFile.durationMs`). A whole podcast's files are named with their date first (`2026-12-10 Title.mp3`), so they sort oldest first. Enclosures listed as `http://` are tried as `https://`. A host that redirects to plain `http://` is refused by Android's cleartext policy, and the episode doesn't play.

### How chapters work

`Mp4Chapters` walks the MP4 box tree and reads only `moov`: `mvhd` for the length, `udta/chpl` for Nero chapters, and otherwise the text track that the audio track names in `tref/chap`, whose samples are the chapter titles. Audiobooks usually keep `moov` at the end, after the audio, so over HTTP the reader skips `mdat` by its size and reads 64 KB blocks with range requests. For a 200 MB file that is about six requests. A chapter is a `Track` with `startMs` and `endMs` in its file. The player gives it a `ClippingConfiguration`, and streams go through a 256 MB `SimpleCache`, so each chapter doesn't fetch the file's index again.

### Adding a provider

Implement `CatalogProvider` and register it in `AppContainer` (`AudioFlixApp.kt`). Items are keyed as `providerId:remoteId`. The download pipeline accepts any provider whose `openDownload` returns an audio file or a zip of audio files. Providers whose titles are several files (folders) override `files()`; with `streamUrl()` as well, titles can be streamed without downloading.

A provider the user opens by link rather than by searching implements `FolderProvider` instead (`listFolder`, `resolveLink`, `folderItem`, `fileItem`, and a `SavedFolderStore` for "Your folders"). Browse then offers it in the Source dropdown, folders get the shared folder screen and the stream-or-download dialog, and `collectFolderFiles` walks the tree into the files of one title. Google Drive, website folders and podcasts are all just that interface. A folder provider that also searches by name sets `searchable` and implements `searchFolders` and `isLink`: the Browse box then searches for words and opens links. `names` says what its folders and files are called on screen ("podcast", "episode").
