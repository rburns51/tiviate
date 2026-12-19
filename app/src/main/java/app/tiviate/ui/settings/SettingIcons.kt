package app.tiviate.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.AvTimer
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChildCare
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.CurrencyRupee
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Grade
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.ImportExport
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockClock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.ManageSearch
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.Opacity
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.ReportProblem
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Scoreboard
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Timelapse
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material.icons.rounded.Tonality
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.ViewColumn
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Settings' row icons (design A), by each row's test tag: one table instead of an icon at every call site, so a new
 * setting without an entry just shows no icon. Tags that end with an id (a league, a team, a backup…) match by start.
 */
internal fun settingIcon(tag: String?): ImageVector? {
    tag ?: return null
    SETTING_ICONS[tag]?.let { return it }
    return SETTING_ICON_PREFIXES.firstOrNull { tag.startsWith(it.first) }?.second
}

private val SETTING_ICON_PREFIXES: List<Pair<String, ImageVector>> = listOf(
    "setting_profile_" to Icons.Rounded.Person,
    "setting_league_" to Icons.Rounded.EmojiEvents,
    "setting_team_" to Icons.Rounded.Shield,
    "epg_enabled_" to Icons.Rounded.Event,
    "epg_rename_" to Icons.Rounded.Edit,
    "epg_remove_" to Icons.Rounded.Delete,
    "epg_up_" to Icons.Rounded.ArrowUpward,
    "epg_down_" to Icons.Rounded.ArrowDownward,
    "backup_restore_" to Icons.Rounded.Restore,
    "sync_peer_" to Icons.Rounded.Devices,
)

private val SETTING_ICONS: Map<String, ImageVector> = mapOf(
    // General
    "setting_language" to Icons.Rounded.Language,
    "setting_start_fullscreen" to Icons.Rounded.Fullscreen,
    "setting_resume_phone" to Icons.Rounded.PlayCircle,
    "setting_guide_screen" to Icons.Rounded.CalendarMonth,
    "setting_autostart" to Icons.Rounded.PowerSettingsNew,
    "setting_guide_back_to_video" to Icons.AutoMirrored.Rounded.Undo,
    "setting_confirm_exit" to Icons.AutoMirrored.Rounded.ExitToApp,
    "setting_play_in_settings" to Icons.Rounded.SmartDisplay,
    // Profiles
    "setting_profiles" to Icons.Rounded.People,
    "setting_add_profile" to Icons.Rounded.PersonAdd,
    "setting_add_kids_profile" to Icons.Rounded.ChildCare,
    // API keys
    "apikeys_guide" to Icons.Rounded.Lightbulb,
    // Remote control
    "setting_updown" to Icons.Rounded.SwapVert,
    "setting_invert_channel_keys" to Icons.Rounded.ImportExport,
    "setting_left_right_zap" to Icons.Rounded.SwapHoriz,
    "setting_ok_list" to Icons.AutoMirrored.Rounded.ViewList,
    "setting_ok_info" to Icons.Rounded.Info,
    "setting_wrap_lists" to Icons.Rounded.Loop,
    "setting_media_buttons" to Icons.Rounded.Headphones,
    "setting_left_archive" to Icons.Rounded.History,
    "setting_option_cards" to Icons.Rounded.Dashboard,
    "setting_remote_buttons" to Icons.Rounded.SettingsRemote,
    // Recording
    "setting_recording_allowed" to Icons.Rounded.FiberManualRecord,
    "setting_recording_folder" to Icons.Rounded.Storage,
    "setting_record_early" to Icons.Rounded.Timer,
    "setting_record_late" to Icons.Rounded.Timer,
    "setting_downloads" to Icons.Rounded.Download,
    "setting_open_recordings" to Icons.Rounded.VideoLibrary,
    // Parental control
    "setting_pin_set" to Icons.Rounded.Pin,
    "setting_lock_settings" to Icons.Rounded.Lock,
    "setting_unlock_minutes" to Icons.Rounded.LockClock,
    "setting_pin_timeout" to Icons.Rounded.Timer,
    "setting_pin_lockout" to Icons.Rounded.Block,
    "setting_pin_change" to Icons.Rounded.Password,
    "setting_pin_recovery" to Icons.Rounded.Key,
    "setting_pin_off" to Icons.Rounded.LockOpen,
    // Playlists
    "playlist_update_all" to Icons.Rounded.Sync,
    "add_stalker" to Icons.Rounded.Router,
    "setting_organise_phone" to Icons.Rounded.PhoneAndroid,
    "setting_plain_names" to Icons.Rounded.TextFields,
    "setting_channel_sort" to Icons.AutoMirrored.Rounded.Sort,
    "setting_number_each_group" to Icons.Rounded.FormatListNumbered,
    "setting_show_numbers" to Icons.Rounded.FormatListNumbered,
    "setting_stream_badges" to Icons.Rounded.HighQuality,
    "setting_one_number_repeats" to Icons.Rounded.Numbers,
    "setting_open_on" to Icons.Rounded.FolderOpen,
    "setting_loose_guide" to Icons.Rounded.Link,
    "setting_guide_id_only" to Icons.Rounded.Fingerprint,
    "setting_favorites_sort" to Icons.Rounded.Star,
    "setting_number_favorites" to Icons.Rounded.Grade,
    "setting_playlist_update" to Icons.Rounded.Update,
    "setting_skip_hidden" to Icons.Rounded.VisibilityOff,
    "setting_update_on_switch" to Icons.Rounded.Autorenew,
    // TV guide
    "epg_refresh" to Icons.Rounded.Refresh,
    "epg_unguided" to Icons.Rounded.LinkOff,
    "epg_clear" to Icons.Rounded.DeleteSweep,
    "setting_epg_past_days" to Icons.Rounded.History,
    "setting_guide_descriptions" to Icons.Rounded.Description,
    "setting_reminder_lead" to Icons.Rounded.Alarm,
    "setting_phone_guide_minutes" to Icons.Rounded.Schedule,
    "setting_reminder_auto_switch" to Icons.Rounded.NotificationsActive,
    "setting_update_on_start" to Icons.Rounded.Autorenew,
    "setting_update_interval" to Icons.Rounded.Update,
    // Sports
    "setting_show_sports" to Icons.Rounded.SportsSoccer,
    "setting_sports_scores" to Icons.Rounded.Scoreboard,
    "setting_sports_best_quality" to Icons.Rounded.HighQuality,
    "setting_sports_hide_scores" to Icons.Rounded.VisibilityOff,
    "setting_goal_alerts" to Icons.Rounded.NotificationsActive,
    "setting_sports_preview" to Icons.Rounded.SmartDisplay,
    // Playback
    "setting_buffer" to Icons.Rounded.Speed,
    "setting_highest_quality" to Icons.Rounded.HighQuality,
    "setting_black" to Icons.Rounded.Tonality,
    "setting_afr" to Icons.Rounded.SlowMotionVideo,
    "setting_surround" to Icons.Rounded.SurroundSound,
    "setting_stereo_upmix" to Icons.Rounded.SurroundSound,
    "setting_passthrough" to Icons.Rounded.Speaker,
    "setting_audio_sync" to Icons.Rounded.AvTimer,
    "setting_live_rewind" to Icons.Rounded.FastRewind,
    "setting_live_rewind_minutes" to Icons.Rounded.Timelapse,
    "setting_rewind_channels" to Icons.Rounded.History, // Sedate rewind-channels
    "setting_rewind_keep_for" to Icons.Rounded.Timer,
    "setting_archive_skip" to Icons.Rounded.FastForward,
    "setting_failover" to Icons.Rounded.AltRoute,
    "setting_repeats_as_sources" to Icons.Rounded.AltRoute,
    "setting_failover_siblings" to Icons.Rounded.AltRoute,
    "setting_film_speed" to Icons.Rounded.Speed,
    "setting_auto_next" to Icons.Rounded.SkipNext,
    "setting_multiview_layout" to Icons.Rounded.GridView,
    "setting_external" to Icons.Rounded.Apps,
    "setting_pip_home" to Icons.Rounded.PictureInPicture,
    "setting_touch_gestures" to Icons.Rounded.TouchApp,
    "setting_follow_tilt" to Icons.Rounded.ScreenRotation,
    "setting_status_bar" to Icons.Rounded.BatteryStd,
    "setting_background_playback" to Icons.Rounded.MusicNote,
    "setting_caption_style" to Icons.Rounded.ClosedCaption,
    "setting_audio_lang" to Icons.Rounded.RecordVoiceOver,
    "setting_subs_all" to Icons.Rounded.Subtitles,
    "setting_subs_english" to Icons.Rounded.Subtitles,
    "setting_display_mode" to Icons.Rounded.AspectRatio,
    "setting_zoom" to Icons.Rounded.ZoomIn,
    "setting_software" to Icons.Rounded.Memory,
    "setting_software_audio" to Icons.Rounded.Memory,
    "setting_tunneling" to Icons.Rounded.Settings,
    "setting_texture_view" to Icons.Rounded.Layers,
    "setting_catchup_guess" to Icons.Rounded.History,
    // Appearance
    "setting_accent" to Icons.Rounded.Palette,
    "setting_ui_style" to Icons.Rounded.Palette,
    "setting_background" to Icons.Rounded.Wallpaper,
    "setting_font_size" to Icons.Rounded.FormatSize,
    "setting_guide_font_size" to Icons.Rounded.FormatSize,
    "setting_transparency" to Icons.Rounded.Opacity,
    "setting_solid_info_bar" to Icons.Rounded.Opacity,
    "setting_animations" to Icons.Rounded.Animation,
    "setting_loading_spinner" to Icons.Rounded.HourglassEmpty,
    "setting_big_logos" to Icons.Rounded.ZoomOutMap,
    "setting_logo_style" to Icons.Rounded.CropSquare,
    "setting_two_line_names" to Icons.Rounded.TextFields,
    "setting_guide_logos_first" to Icons.Rounded.Image,
    "setting_logo_folder" to Icons.Rounded.FolderOpen,
    "setting_logo_folder_off" to Icons.Rounded.FolderOff,
    "setting_clear_images" to Icons.Rounded.DeleteSweep,
    "setting_show_all" to Icons.Rounded.LiveTv,
    "setting_show_favorites" to Icons.Rounded.Star,
    "setting_show_recent" to Icons.Rounded.History,
    "setting_show_catchup" to Icons.Rounded.Replay,
    "setting_group_counts" to Icons.Rounded.Numbers,
    "setting_playlist_sections" to Icons.Rounded.ViewAgenda,
    "setting_home_watch_next" to Icons.Rounded.Home,
    "setting_favorites_only" to Icons.Rounded.Star,
    "setting_manage_groups" to Icons.Rounded.Folder,
    "setting_guide_overlay" to Icons.Rounded.Layers,
    "setting_guide_small_preview" to Icons.Rounded.PictureInPicture,
    "setting_two_line_titles" to Icons.Rounded.TextFields,
    "setting_genre_colours" to Icons.Rounded.Palette,
    "setting_guide_highlight" to Icons.Rounded.Highlight,
    "setting_tv_guide_span" to Icons.Rounded.Schedule, // Sedate TV
    "setting_list_preview" to Icons.Rounded.SmartDisplay,
    "setting_stay_on_list" to Icons.AutoMirrored.Rounded.ViewList,
    "setting_autoplay" to Icons.Rounded.PlayArrow,
    "setting_list_programme" to Icons.Rounded.Tv,
    "setting_list_description" to Icons.Rounded.Description,
    "setting_programmes_beside_list" to Icons.Rounded.ViewColumn,
    "setting_panel_timeout" to Icons.Rounded.Timer,
    "setting_search_favorites_first" to Icons.Rounded.Star,
    "setting_search_history" to Icons.Rounded.ManageSearch,
    "setting_search_library" to Icons.Rounded.Movie,
    "setting_programme_history" to Icons.Rounded.History,
    "setting_show_source" to Icons.Rounded.Info,
    "setting_banner_timeout" to Icons.Rounded.Timer,
    "setting_clock_size" to Icons.Rounded.Schedule,
    "setting_clock_date" to Icons.Rounded.Today,
    "setting_clock_corner" to Icons.Rounded.PictureInPictureAlt,
    // Other
    "setting_recent_count" to Icons.Rounded.History,
    "setting_recent_delay" to Icons.Rounded.Timer,
    "clear_history" to Icons.Rounded.DeleteSweep,
    "backup_now" to Icons.Rounded.Backup,
    "backup_pick" to Icons.Rounded.Restore,
    "backup_move" to Icons.Rounded.Devices,
    // About
    "about_check_updates" to Icons.Rounded.SystemUpdate,
    "setting_check_updates" to Icons.Rounded.Update,
    "setting_test_builds" to Icons.Rounded.Science,
    "about_send_logs" to Icons.Rounded.BugReport,
    "about_send_report" to Icons.AutoMirrored.Rounded.Send,
    "setting_auto_crash_reports" to Icons.Rounded.ReportProblem,
    "support_paypal_open" to Icons.Rounded.Payments,
    "support_upi_open" to Icons.Rounded.CurrencyRupee,
    "about_privacy_open" to Icons.Rounded.PrivacyTip,
    // Sync
    "setting_sync_mode" to Icons.Rounded.Sync,
    "setting_sync_auto" to Icons.Rounded.Autorenew,
    "setting_sync_now" to Icons.Rounded.Sync,
    "setting_sync_send" to Icons.Rounded.Upload,
    "setting_sync_take" to Icons.Rounded.Download,
    "sync_drive_sign_out" to Icons.Rounded.PowerSettingsNew,
    "sync_folder_pick" to Icons.Rounded.FolderOpen,
)
