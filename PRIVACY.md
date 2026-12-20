# Sedate TV Privacy Notice

This notice applies to the Sedate TV app. Sedate TV is based on Tiviate by Amit Kumar (Amitk2108), licensed under GPL-3.0. The original project has a separate [Tiviate privacy notice](https://github.com/Amitk2108/tiviate/blob/main/PRIVACY.md).

## Playlists and Playback

A Sedate TV account is not required to play a playlist. Sedate TV stores your playlists, provider credentials, and settings on your device. If you use account sync, device sync, or export a backup, applicable data is also copied to the destination you select.

The app connects to your playlist and TV guide providers to load channels, guide data, and streams. Those providers receive the requests needed to deliver their service. Sedate TV checks [GitHub](https://github.com/rburns51/tiviate) for releases. Optional metadata, subtitle, and sports features connect to their respective services when used.

## Accounts and Sync

If you sign in to a Sedate TV account, the app communicates with the account server. Account sync can send playlist URLs and provider credentials, guide sources, favorites, viewing history and progress, profiles, reminders, and settings to that server so they can be used on your connected devices. Recordings are not transferred through account sync.

Device sync and exported backups are separate from account sync. A backup file can contain playlist credentials. Store backup files where only authorized people can access them.

## Smart Match

Smart Match is an optional search feature that uses an OpenRouter API key you provide. When Smart Match runs, the app sends your search text and the device’s current date, time, and time zone to OpenRouter. A matching request can also include a shortlist of relevant program titles, airtimes, channel names, and channel group names from your guide and playlists. OpenRouter routes the request to the selected model. To disable Smart Match, remove the OpenRouter key in Settings.

## Google Drive Recordings

If you choose Google Drive as the recording location, Sedate TV uploads recordings from your device to the **Sedate TV recordings** folder in your Google Drive. Uploads can start while a recording is in progress. Sedate TV removes the local copy after it verifies the completed upload. The app reads the Drive copy when you play a cloud recording.

Sedate TV requests Google Drive access limited to files it creates or uses through that permission, not general access to your Drive. Recordings go from your device to Google, not to Sedate TV’s account server. Google Drive sign-in for recordings is stored on the device and is not included in app backups or device sync.

To disconnect, sign out in **Settings → Recording** or revoke Sedate TV’s access under **Third-party apps and services** in your Google Account. Disconnecting does not delete recordings already in Drive. Google’s privacy policy applies to data stored in Drive.

## Diagnostic Logs

Sedate TV does not automatically send crash or problem reports to a developer. **Send logs** in Settings and **Send a report** after an unexpected closure open Android’s share sheet. You choose whether and where to share the file.

The file can include app and device details, crash information, playback activity, and recent errors. Sedate TV redacts known sign-in details and sensitive parts of URLs before sharing. Review the log before sending it.
