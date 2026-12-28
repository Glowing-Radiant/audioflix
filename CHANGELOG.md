# Changelog

Every release needs an entry here. The release workflow copies the section for the tagged version
into the GitHub release, and the in-app updater shows it on the update screen.

Add changes under **Unreleased** as you make them, grouped under `### Added`, `### Changed`,
`### Fixed` or `### Removed`. Write each line for listeners: say what changed for them, not how
the code changed. `scripts/release.sh` turns Unreleased into the new version's section.

## [Unreleased]

## [0.15.2] - 2026-12-29

### Changed
- AudioVault's Featured page is kept on the phone and refreshed about once a day, instead of every time AudioFlix opens. It shows faster, also works without internet, and puts less load on AudioVault.

## [0.15.1] - 2026-12-28

### Fixed
- Casting: when the phone loses Wi-Fi, the list of devices says so, and finds TVs and speakers again once Wi-Fi is back.

## [0.15.0] - 2026-12-27

### Added
- Casting to TVs and speakers with Google Cast. Choose Cast at the top of the player, then the device; choose This phone to come back. Downloaded and streamed titles, chapters, previews and shorts can all be cast. Your place is kept, and speed, skipping, the sleep timer, the lock screen controls and the volume keys work on the TV. The equalizer and volume leveling only work on the phone. The first time, Android 17 asks to let AudioFlix find nearby devices.

## [0.14.0] - 2026-12-13

### Added
- Podcasts, a new source in Browse. Search for a podcast by name, or paste its feed address or its Apple Podcasts page. A podcast's page has its description and its episodes, newest first, each with the date it came out and how long it is. Stream or download one episode, or the whole podcast as one title, which plays oldest first. Podcasts you open are kept under Your podcasts. Nothing to sign in to.
- Episodes streamed from a podcast know how long they are before you play them.
- Featured podcasts on the Podcasts page: the top podcasts in your region, and in the categories you pick. Choose a language to add podcasts popular in it.
- Settings, Sources, Podcasts lets you choose the region, the language and the categories for Featured. The region also decides where search looks first.
- Podcasts in your library can be checked for new episodes when AudioFlix opens or every day in the background, with a notification when there are some. New episodes of a podcast you downloaded can download by themselves. Check now does it straight away.
- Settings has a Help page: the manual for AudioFlix, a heading for each part of the app.

### Changed
- Screens have fewer lines to swipe past. The explanations under buttons and settings, such as "No account needed", have moved to Settings, Help.

## [0.13.0] - 2026-12-11

### Added
- Settings, under Playback, has skip buttons you can set: back and forward can each move 5, 10, 15 or 30 seconds in the player, on the lock screen and from headset controls.
- A notification says when a download finishes or fails, with the title and, for a failure, the reason, so you don't have to open the app to find out.
- A sleep timer on the player. Tap Sleep timer to pause playback after 30 minutes of listening, and tap it again to turn it off. Touch and hold it (or use TalkBack's actions) for other lengths, the end of the episode, or 10 more minutes. The volume fades out before it pauses. In Settings, under Playback, choose the default length, the fade, and whether waking the screen starts the timer over or the screen going off starts it.

## [0.12.0] - 2026-12-09

### Added
- An equalizer, with separate settings for the phone speaker and for headphones. AudioFlix uses the right one by itself and switches when you connect or disconnect headphones. Choose Clearer voices, Warm or Cinema, or choose Custom and set five bands yourself, from bass to treble. On the phone speaker, each of them also cuts the deep bass it can't play, so it stays clear when loud. Find it in Settings under Sound.
- Volume leveling, gentle or strong, so quiet dialogue comes up and loud explosions come down. Like the equalizer, it's set separately for the phone speaker and for headphones.
- A Sound button on the player switches the equalizer and volume leveling for whatever you're listening through, without leaving the player.
- The equalizer and volume leveling are off until you turn them on, so AudioFlix sounds as it did until you choose otherwise.

### Changed
- Shorts play straight from your downloaded titles instead of from copies, so they take no storage and the Space for shorts setting is gone. Shorts are ready about three times sooner: about 30 are kept ready while Shorts is on, and new ones arrive in seconds as you swipe.
- Shorts are always evened out in volume, with gentle volume leveling unless you've chosen strong, so one short isn't much louder than the last.

### Fixed
- Continue from here on a short now starts the title right where the short was. In some MP3 titles it could start a few seconds away. Previews and shorts also now cut exactly where they mean to in those titles.

## [0.11.0] - 2026-12-09

### Added
- Shorts, off unless you turn it on in Settings › Shorts: a tab between Library and Browse that plays one-minute clips from your downloaded titles, one after another. Swipe up for the next short and down for the previous one (with TalkBack, two fingers, or the Next short and Previous short actions). Continue from here plays the title from that moment, and Open title shows its page. After each swipe, TalkBack lands on the short itself: its number, title and play or pause, with its buttons and the top bar after it. While Shorts is on, it fills the space set aside for it with shorts in the background (not in battery saver), so the tab plays at once and swiping rarely waits; then it makes more as you swipe. Shorts are kept between visits, opening on the first one you haven't heard. Shorts skips the last part of titles you haven't finished, never plays the same moment twice, and learns from what you skip and what you hear to the end.
- Settings has a Shorts page: turn Shorts on, then choose clips from all downloaded titles, ones you haven't played, ones you've played, or only parts you've already heard; movies, shows or both; how long each short is; whether to avoid spoilers, play the next short by itself, or open with a whoosh; and how much space shorts may take (100 MB unless you change it), after which the ones you've heard are removed, oldest first. You can also turn off learning or forget what Shorts has learned.

## [0.10.0] - 2026-12-09

### Added
- Previews: a title's page has Play preview, which plays a trailer of under a minute cut from the title's most dramatic moments. A rumble opens it, whooshes and echoes carry each cut, a boom lands on the strongest moment, tension builds before the last one, and a final hit rings out. It skips the opening and the last part of the title, so there are no spoilers.
- A preview is kept once it's made, so playing it again starts at once. New preview picks different moments. Previews don't change where you left off in the title, and Play the full title on the player starts the title itself.
- Downloaded titles, and titles streamed from Google Drive, websites or phone folders, can be previewed. A streamed title fetches only the parts the preview listens to, not the whole title.

## [0.9.0] - 2026-12-07

### Added
- AudioFlix shows up when another app asks which app to open an audio file or a zip file with, such as a file manager or a chat app.
- An audio file opened with AudioFlix plays straight away and opens the player, without being added to your library. To keep it, choose Add to library on the player. When the other app only lets AudioFlix read the file for a while, adding it copies it into AudioFlix, so it keeps playing.
- A zip file opened with AudioFlix is checked for audio AudioFlix can play, then unpacked and added to your library, ready to play. A zip with no playable audio, or one that's damaged or password-protected, isn't added, and AudioFlix says why.

## [0.8.0] - 2026-12-03

### Changed
- Stream now plays a title straight away and opens the player, without adding it to your library. Where you left off is still remembered, so streaming it again picks up from there.
- Adding to your library is now a choice of its own, next to Stream and Download. A title you're streaming can also be added from the player or from its page.
- Playing or resuming a title from the Library list opens the player, as playing from a title's page already did.
- A folder's page has a button to stream the whole folder, and folders and audio files in a list have a Stream action for TalkBack.

## [0.7.1] - 2026-11-20

### Added
- Recordings from the newer kinds of website sources show their description: when you choose whether to stream or download one, and on its page in your library once it's added.

## [0.7.0] - 2026-11-20

### Added
- More kinds of websites work as a website source. On some sites where people share recordings, paste a person's profile page to browse everything they've shared and add it all as one title, or paste the page of one recording to stream it or download it.

## [0.6.0] - 2026-11-19

### Added
- Settings, under App updates, lets you choose how many connections an update downloads over at once, from 1 to 8. More is usually faster; on a weak or patchy network, fewer can be more dependable. It's 6 unless you change it.

### Changed
- App updates cope better with weak or patchy networks. Each part of the download gets more tries, and if the connection keeps dropping, the download carries on by itself over fewer connections, saying so on the update screen.
- Every downloaded update is checked before it's installed: its size and fingerprint against what was published, and that Android can read it as the right version of AudioFlix, signed the same way. One that arrived damaged is downloaded again once over a single connection. If Android still can't read it, trying again downloads it afresh instead of reusing the damaged copy.

### Fixed
- An update download that takes more than an hour no longer fails when the download link expires: AudioFlix gets a new link and carries on.
- If an update was replaced on the server part way through a download, the two versions could be pieced together. Pieces from a different version are now thrown away.

## [0.5.0] - 2026-11-19

### Added
- Phone folders as a fourth source in Browse: choose a folder on your phone, SD card or USB drive with the system folder picker, and browse it like a Drive folder. A whole folder or a single file can be played where it is, or copied into AudioFlix so it stays even if the folder is moved. Copying works without an internet connection.
- Faster downloads for AudioVault, Google Drive and website folders: a file comes down over several connections at once, the same way app updates do. Each source has its own switch in Settings, with what it means for that source. It's on for Google Drive and website folders, and off for AudioVault unless you turn it on, since AudioVault is a small volunteer-run site.
- Auto-rewind, in Settings under Playback: when you press play after pausing, AudioFlix goes back 5 seconds, or 30 seconds if the pause was 30 minutes or longer. It's off unless you turn it on, and all three amounts can be changed. It also works after a phone call, unplugging headphones, or closing the app.
- The Library can be sorted by recently played, title, or source. Sorted by source, each source has its own heading.
- A streamed folder's page has a button to browse that folder at its source, and a "Check the folder for new files" option that adds files put there since.
- Titles with subfolders, such as seasons, list each subfolder's tracks under its own heading.

### Changed
- The Account tab is now Settings, in categories: Playback, Downloads and storage, a page for each source (its account, faster downloads and support links), and App updates.
- Adding a title for streaming says straight away that it's working, and carries on if you leave the screen. The result is announced wherever you are.

### Fixed
- A Drive or website folder added for streaming could show up in the Library with nothing in it, for good, if you left the folder screen while its files were still being read (which can take a while for audiobooks). Titles are now added only once all their files are read, and a title left empty this way is repaired when you open it.

## [0.4.0] - 2026-11-18

### Added
- Website folders as a third source in Browse: paste the address of a folder a website lists its files in, like https://example.com/audio/, and browse its folders with nothing to sign in to. Folders you open are kept under "Your folders", and a whole folder (subfolders included) or a single file can be added to your library to stream or to download, the same as a Google Drive one. Zip files can only be downloaded, and addresses have to start with https://.

### Changed
- The address box in Browse keeps what you typed for each source separately, so switching source doesn't clear it.

## [0.3.1] - 2026-11-17

### Changed
- App updates download much faster: the update now comes down over several connections at once, and if a download is interrupted, trying again carries on where it stopped instead of starting over.

## [0.3.0] - 2026-11-17

### Added
- Google Drive as a second source in Browse: paste a link to a folder or file shared as "Anyone with the link" and browse its folders, with no Google account. Folders you open are kept under "Your folders".
- Add a whole Drive folder (subfolders included) or a single file to your library, either to stream or to download. Streaming plays straight from Drive and takes no space; downloads work offline, and zip files in them are unpacked.
- A streamed title can be downloaded later from its page, keeping your listening progress, and a downloaded one can go back to streaming with "Remove download, keep streaming".
- The player says why playback stopped when a file can't be played, for example when Drive is limiting a popular file.
- Audiobook files (m4b and m4a) with chapters show each chapter as its own track, streamed or downloaded. Next and previous move between chapters, listening progress is kept per chapter, and when a title has several books, the track list puts each book's chapters under its own heading.
- Streamed audio is kept in a small cache on the phone, so moving between chapters or going back doesn't download the same part again.

## [0.2.0] - 2026-10-29

### Added
- The Library filter and the Browse category can be changed from TalkBack's actions menu, without opening the list.
- Browse results have Download and View summary actions in TalkBack's actions menu. Activating a title still opens its details first.
- Title details in Browse can show a short summary from Wikipedia: the first few sentences of the film's plot or the show's premise, so it says what happens without giving away the ending. Summaries are saved on the phone, so each title is looked up only once.
- AudioFlix keeps to AudioVault's limit of 25 downloads a day. Title details and the Account screen say how many are left and, once they're used up, when the next one is available.
- The Account screen links to AudioVault's support page and Discord.

## [0.1.0] - 2026-10-29

### Added
- Browse AudioVault's featured titles, recently added movies and shows, the full catalogs, and search.
- Download movies and shows for offline listening, with a progress notification, resume after interruptions and an optional Wi-Fi-only setting.
- Library with filters for movies, shows, in progress, downloads and finished titles.
- Player with background playback, lock screen and Bluetooth controls, 10 second back and 30 second forward, episode skipping and speeds from 0.75x to 2x.
- Listening progress saved for every movie and episode, with options to mark them played or unplayed.
- In-app updates: AudioFlix checks for new versions when it starts, shows what changed, and downloads and installs the update. You can also check from the Account screen.
- Screen reader support throughout: labelled controls, headings, spoken durations and announced download progress.
