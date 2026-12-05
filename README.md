# Specula

Fully offline Android screen recorder. Companion app to Fotolocale: approved
recordings land in the shared `Pictures/Specula` folder, which Fotolocale
picks up automatically as a writable album.

## Offline guarantee

The manifest declares no `INTERNET` permission, so Android itself blocks all
network access for the app. Verify it in `app/src/main/AndroidManifest.xml`.

## Recording quality

- Video: H.264 in an MP4 container at the display's native resolution and
  refresh rate (clamped only if the hardware encoder cannot handle it).
  Bitrate scales with resolution and frame rate (~0.15 bits per pixel per
  frame, between 6 and 50 Mbps), so compression stays light while the file
  remains playable everywhere.
- Audio: internal playback capture (what the phone plays, not the mic),
  48 kHz stereo AAC at 256 kbps.

## Flow

1. **Begin Specula** on the home page arms the recorder: Android asks for
   screen-capture consent (every session, an OS rule), then the floating dot
   appears and the app steps aside.
2. The dot is draggable. Tapping it expands it in place into a round record
   button, a pause button and a square stop button, drawn in translucent
   system colors. While recording, the dot shows elapsed time (mm:ss),
   frozen during pause.
3. The square button finalizes the file into a private temp folder and opens
   the review player: scrub, watch, listen, then **Keep** or **Delete**.
   Delete removes the temp file; it never reaches the Specula folder.
4. On Keep, scrub to the frame that should represent the recording, confirm
   it, then name the recording.
5. The video moves to `Pictures/Specula/<name>.mp4` (visible and editable in
   Fotolocale). The chosen frame and title are stored only inside Specula's
   private storage and power the collapsible gallery on the home page; they
   never appear in Fotolocale or the system gallery.

If the app is closed mid-review, the recording waits on the home page as an
"Unreviewed recording" card.

## Building the APK

Same browser-only flow as Fotolocale:

1. Unzip this project.
2. Upload the contents to a new private GitHub repository.
3. The included workflow builds automatically: download `Specula.apk` from
   the run's artifact, or from the direct-download link in the Releases tab.

Known-good stack: Gradle 8.11.1, AGP 8.10.1, Kotlin 2.0.21,
compose-bom 2024.12.01, compileSdk/targetSdk 36, minSdk 30, JDK 17.

## Notes and Android-imposed limits

- Screen-capture consent must be granted each session; Android does not allow
  apps to skip it.
- Internal audio capture only receives sound from apps that permit it.
  Media, game and untagged audio is captured; apps can opt out, and
  DRM-protected players (some streaming apps) come through silent or with a
  black screen. Phone calls are never capturable.
- The recording resolution is fixed at the orientation active when recording
  starts; rotating mid-recording letterboxes the content.
- The floating dot itself is not part of the recording only on displays that
  exclude overlays from capture; on most phones it is captured. Keep it over
  unimportant screen areas, or pause before repositioning.
- First launch asks for the display-over-other-apps permission (floating
  controls), audio (internal sound) and notifications (the recording
  service's status entry).

## What's new in 1.3.1

- **The post-save hide offer now fires reliably.** Detecting whether the
  Specula album is locked no longer depends solely on Fotolocale's albums
  endpoint: if that query fails for any reason, the presence of vaulted
  Specula items (the same query behind the lock badges) proves the lock,
  so the "hide now?" dialog appears right after saving as intended. The
  tap-on-thumbnail ask remains the fallback for "Later".

## What's new in 1.3

- **Hide right after saving.** If the Specula folder is locked in
  Fotolocale, keeping a recording now immediately offers to hide it:
  Fotolocale opens on a single confirmation and the video goes straight
  into the vault. Requires Fotolocale 1.4.3 for the locked-album bridge.
  Choosing "Later" is safe too: the first tap on the new thumbnail makes
  Fotolocale ask the same question instead of failing with "Item not
  found".

## What's new in 1.2

- **Fixed: landscape recordings came out tiny.** The capture canvas was
  sized from the panel's natural portrait dimensions, which never swap with
  rotation, so a landscape screen was letterboxed to less than half size
  inside a portrait frame. The canvas now follows the orientation the phone
  is in when recording starts: landscape recordings are full-resolution
  landscape videos.
- **Rotation during a recording is handled.** The video canvas stays fixed
  for the file (an MP4 track cannot change resolution mid-stream), so
  rotating mid-recording shows the rotated screen aspect-correct and
  centered with black bars, the standard behavior of screen recorders. The
  floating bubble now also pulls itself back onto the screen after a
  rotation instead of drifting out of reach along with the stop button.

## What's new in 1.1

- **The gallery survives Fotolocale's lock.** When the Specula album is
  locked and hidden inside Fotolocale, its files leave shared storage, but
  the home gallery keeps its thumbnails and titles, marked with a small lock
  badge. This works through Fotolocale's vault bridge (1.4+), a channel
  protected by a signature-level permission that Android grants only to apps
  signed with the same committed key; to the rest of the system the hidden
  content remains invisible.
- **Tapping a thumbnail opens the recording in Fotolocale**, in its full
  viewer. Hidden recordings pass through Fotolocale's fingerprint gate first.
  Long-press plays inside Specula instead (hidden ones stream through the
  bridge). If Fotolocale is missing, tap falls back to the internal player.
- **Self-healing gallery.** Entries whose video went through a vault round
  trip (lock, then unlock) are relinked to the restored file automatically.
  Videos found in Pictures/Specula with no gallery entry (for example after
  a reinstall wiped the private index) are adopted: the filename becomes the
  title and a fresh thumbnail frame is generated. Entries are only removed
  when both shared storage and a reachable bridge confirm the video is gone.
- The app now asks for gallery read access once: Android drops an app's
  ownership of its old MediaStore entries after a reinstall, and relinking,
  adoption and playback of pre-reinstall videos need it.

## Signing and updates (read once)

The repo now contains `app/shared-signing.keystore` (the same key as the
Fotolocale repo) and every build is signed with it. From 1.1 onward, updates
install in place. Moving to the fixed key requires one last clean install:

1. Finish or delete any pending "Unreviewed recording" (temp files die with
   an uninstall). Your saved videos in Pictures/Specula are safe.
2. Uninstall Specula and install the 1.1 APK. The private gallery index is
   lost with the uninstall, but on first launch the app adopts every video
   it finds in Pictures/Specula, so the gallery rebuilds itself with
   filenames as titles and regenerated thumbnails (your hand-picked
   representative frames from before cannot be recovered).
3. Install Fotolocale 1.4 from its repo; the vault bridge needs both.

## Collaborators

Claude
