#!/usr/bin/env python3
"""TV Pilot rulebook source. Run: python3 tools/gen_rulebook.py  ->  app/assets/rulebook/*.json

Every entry says verified=false unless it was confirmed on Syed's TVs. Sources for the research-backed facts are in
the "sources" lists. The app treats unverified rules as hints: it always verifies after each action and logs what it
really sees (learn log) so these can be corrected from real data.
"""
import json, os

VERSION = "1.2.0-r1 (2026-10-22)"
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "assets", "rulebook")

PLAY = ["Play", "Resume", "Continue Watching", "Continue", "Watch Now", "Watch", "Start Watching", "Play Episode",
        "Start Over", "Play from beginning", "Watch Free", "Abhi Dekhein", "Dekhein"]

# ---------------------------------------------------------------------------------------------------------------
GENERIC = {
  "id": "generic", "label": "Any Android TV app", "packages": [], "verified": True, "tree": "unknown",
  "notes": [
    "Android TV is driven by the D-pad: focus moves to the nearest focusable element in the pressed direction; OK selects the focused element.",
    "Most apps: a left navigation rail (Home, Search, Movies, Shows, My List, Settings) and horizontal rows of tiles stacked vertically.",
    "Prefer a deep link or the app's search over browsing. Always check which element has the focus highlight before pressing OK.",
    "BACK closes overlays/dialogs and goes up one screen; on a home screen BACK usually opens the rail or an exit dialog - never confirm Exit."],
  "buttons": {
    "play": PLAY,
    "episodes": ["Episodes", "Seasons", "All Episodes", "Episode List", "Season"],
    "search": ["Search", "Find", "Search movies & series", "Search movies and shows", "Search titles", "Khojein"],
    "skip": ["Skip Intro", "Skip Recap", "Skip Ad", "Skip Ads", "Skip", "Skip Credits"],
    "keep_watching": ["Continue Watching", "Keep Watching", "I'm still watching", "Yes", "Continue"],
    "dismiss": ["Not Now", "Later", "Maybe Later", "No Thanks", "Cancel", "Close", "Skip for now", "Dismiss"]},
  "dialogs": [
    {"when": ["are you still watching", "still watching", "continue watching?"], "press": ["Continue Watching", "Keep Watching", "Yes", "Continue"]},
    {"when": ["update available", "new version", "rate us", "enjoying the app", "turn on notifications"], "press": ["Not Now", "Later", "Maybe Later", "No Thanks", "Skip"]},
    {"when": ["do you want to exit", "exit app", "are you sure you want to exit", "quit"], "press": ["No", "Cancel", "Stay"], "key": "BACK"},
    {"when": ["skip intro", "skip recap"], "press": ["Skip Intro", "Skip Recap"], "only_if": "user asked to skip or rule skip_intro"}],
  "screens": {
    "home": {
      "looks": "Hero/billboard at the top, then horizontal rows of posters; optional left rail of icons that expands to labels when focused.",
      "focus": "UP/DOWN moves between rows (the row scrolls into view, focus keeps its column); LEFT/RIGHT moves along a row; LEFT from the first tile enters the rail; RIGHT from the rail returns to content.",
      "ascii": "+----+--------------------------------------+\n|rail| HERO  (title, Play, More info)        |\n| H  |--------------------------------------|\n| S  | Row 1: [tile][tile][tile][tile] ->    |\n| M  | Row 2: [tile][tile][tile][tile] ->    |\n| ...| Row 3: ...                            |\n+----+--------------------------------------+"},
    "search": {
      "looks": "A text box with either the system keyboard (IME) or the app's own letter grid (a-z, 0-9, space, delete); results appear beside or below.",
      "focus": "Grid keyboards: D-pad moves between letter keys, OK types. With the system IME: text can be typed directly. After typing, results are RIGHT of a left-side keyboard or BELOW a top keyboard.",
      "ascii": "+------------+-------------------------------+\n| [ query  ] | results grid                  |\n| a b c d e f| [tile][tile][tile][tile]      |\n| g h i j k l| [tile][tile][tile][tile]      |\n| ...  space | ...                           |\n+------------+-------------------------------+"},
    "detail": {
      "looks": "Big backdrop, the title (or its logo), metadata, a row of buttons (Play/Resume, Trailer, Add to list), episodes/seasons and 'More like this' below.",
      "focus": "Focus starts on the primary button (Play/Resume). DOWN goes to Episodes/Seasons, then 'More like this'.",
      "ascii": "+--------------------------------------------+\n| TITLE / logo        2021 . U/A 13+ . 3 Seasons |\n| [> Play] [Trailer] [+ My List]             |\n| Season 1 v | Ep1 [] Ep2 [] Ep3 [] ->       |\n| More like this: [tile][tile][tile]         |\n+--------------------------------------------+"},
    "episodes": {
      "looks": "A season selector (tabs, dropdown or a vertical list on the left) and a list of episodes with numbers/thumbnails.",
      "focus": "Season tabs: LEFT/RIGHT; season lists: UP/DOWN on the left then RIGHT into episodes. Episodes scroll as focus moves. OK on an episode plays it.",
      "ascii": "+-----------+--------------------------------+\n| Season 1  | 1. Pilot                        |\n| Season 2 <| 2. ...                          |\n| Season 3  | 3. ...                          |\n+-----------+--------------------------------+"},
    "player": {
      "looks": "Full-screen video. An overlay (title, seek bar, Pause, Subtitles, Next episode) appears on OK/DOWN and hides after a few seconds.",
      "focus": "PLAY_PAUSE toggles; LEFT/RIGHT seek when the bar shows; BACK leaves the player. 'Skip Intro'/'Next Episode' buttons take focus by themselves when shown."},
    "profile": {
      "looks": "'Who's watching?' with round or square avatars in a row.",
      "focus": "LEFT/RIGHT between avatars; the last used profile is usually focused already; OK selects."},
    "login": {"looks": "Sign-in / phone number / QR code / activation code.", "focus": "Cannot be completed by TV Pilot - tell the user to sign in."},
    "dialog": {"looks": "A small centered box with 1-3 buttons.", "focus": "LEFT/RIGHT or UP/DOWN between buttons; OK presses."}},
  "ask_user_when": ["the title exists in several installed apps and none was named",
                    "several different titles match (e.g. a show and a movie with the same name)",
                    "a profile must be chosen and no default profile is set",
                    "the app needs sign-in or a subscription"]
}

YOUTUBE_SCREENS = {
  "home": {
    "looks": "Dark UI, left rail of icons (profile, Search magnifier, Home, Shorts, Subscriptions, Library), rows of 16:9 video thumbnails with titles under them.",
    "focus": "Rail is on the far left; RIGHT goes into the rows. Topic chips row at the top of Home.",
    "signature": {"text_any": []},
    "ascii": "+--+-------------------------------------------+\n|Me| [All][Music][Gaming][News] chips           |\n|Q | [thumb ][thumb ][thumb ][thumb ] ->        |\n|H | title   title   title   title              |\n|Sh| [thumb ][thumb ][thumb ][thumb ] ->        |\n|Su|                                            |\n+--+-------------------------------------------+"},
  "search": {
    "looks": "Text box at the top, an on-screen letter keyboard on the left/bottom, suggestions list, result thumbnails on the right/below.",
    "focus": "Typing with `input text` works when the search box has focus. After results load, DOWN/RIGHT reaches the result rows; the first result row is videos/channels mixed."},
  "detail": {"looks": "YouTube has no title page for videos: selecting a thumbnail starts playback. Channel pages have tabs: Home, Videos, Shorts, Live, Playlists.",
             "focus": "On a channel page, the tab row is near the top; RIGHT to 'Videos', DOWN into the grid, newest first."},
  "player": {"looks": "Full-screen video; overlay with title, seek bar, controls, and 'Skip ad' at the bottom right during ads.",
             "focus": "During ads, 'Skip' takes focus after ~5 s; OK presses it. BACK exits the player."}
}

STREAMING_GLOBAL = [
 {"id": "youtube", "label": "YouTube", "packages": ["com.google.android.youtube.tv", "com.google.android.youtube.tvunplugged"],
  "aliases": ["youtube", "yt"], "verified": False, "tree": "none",
  "justwatch": ["youtube", "youtubepremium"],
  "search_link": {"url": "https://www.youtube.com/results?search_query=%s", "verified": True, "lands_on": "results",
                  "note": "Used since 1.0; Syed says YouTube works well this way."},
  "watch_link": {"url": "https://www.youtube.com/watch?v=%s"},
  "notes": ["Cobalt (web) renderer: the accessibility tree is almost empty, so screens are read from the screenshot.",
            "Selecting a video thumbnail plays it directly (no detail page).",
            "'Latest video of X': search X, open the CHANNEL result (round avatar), go to the Videos tab, play the first tile."],
  "search": {"entry": ["link", "rail:Search"], "typing": "input_text", "results": "rows below the box"},
  "buttons": {"play": ["Play"], "skip": ["Skip", "Skip ad", "Skip ads"]},
  "screens": YOUTUBE_SCREENS,
  "sources": ["https://discuss.appium.io/t/uiautomatorviewer-not-showing-entire-ui-tree-for-app-on-androidtv/30828",
              "https://issuetracker.google.com/issues/359245752", "https://www.home-assistant.io/integrations/androidtv_remote/"]},
 {"id": "tizentube", "label": "TizenTube", "packages": ["io.gh.reisxd.tizentube.cobalt"], "aliases": ["tizentube", "youtube", "yt"],
  "verified": False, "tree": "none",
  "component": "io.gh.reisxd.tizentube.cobalt/dev.cobalt.app.MainActivity",
  "search_link": {"url": "https://www.youtube.com/results?search_query=%s", "verified": True, "lands_on": "results"},
  "notes": ["Same YouTube TV interface as YouTube (Cobalt) with ad blocking and SponsorBlock: read it from the screenshot."],
  "search": {"entry": ["link"], "typing": "input_text"}, "screens": YOUTUBE_SCREENS},
 {"id": "ytmusic", "label": "YouTube Music", "packages": ["com.google.android.youtube.tvmusic"], "aliases": ["youtube music", "yt music"],
  "verified": False, "tree": "none",
  "search_link": {"url": "https://music.youtube.com/search?q=%s", "verified": False, "lands_on": "results"},
  "notes": ["Cobalt UI like YouTube. Songs/albums/artists rows; OK on a song plays it."]},
 {"id": "netflix", "label": "Netflix", "packages": ["com.netflix.ninja"], "aliases": ["netflix"], "verified": False, "tree": "none",
  "justwatch": ["netflix", "netflixbasicwithads", "netflixkids"],
  "title_link": {"from": "justwatch", "https": True, "component": "com.netflix.ninja/.MainActivity", "category": "android.intent.category.LEANBACK_LAUNCHER",
                 "flags": "0x10808000", "extras": "--es source 30", "force_stop": True, "lands_on": "detail",
                 "note": "/title/<id> opens the title page; /watch/<id> starts playing. Netflix ignores links while running, so it's force-stopped first. Without source=30 it only opens/resumes."},
  "search_link": {"url": "https://www.netflix.com/search?q=%s", "verified": False, "lands_on": "search"},
  "notes": ["Custom renderer (no Android views): the accessibility tree is empty, read the screen from the screenshot and move with the D-pad.",
            "Profile picker 'Who's watching?' may appear after launch; the last used profile is focused, OK picks it. Sometimes it's skipped.",
            "Left rail: Profile, Search (magnifier), Home, Shows, Movies, Games, New & Popular, My List. It expands when focused.",
            "Title page: Play/Resume is focused first; 'Episodes & more' / season selector below. Episodes list: seasons on the left, episodes on the right."],
  "search": {"entry": ["rail:Search"], "keyboard": "grid on the left (a-z, 0-9, space, delete)", "typing": "input_text",
             "results": "grid to the RIGHT of the keyboard"},
  "buttons": {"play": ["Play", "Resume", "Play Episode", "Continue Watching"], "episodes": ["Episodes", "Episodes & more", "Seasons"],
              "skip": ["Skip Intro", "Skip Recap", "Next Episode"], "profile_default": "focused"},
  "dialogs": [{"when": ["are you still watching"], "press": ["Continue Watching"]}],
  "screens": {
    "home": {"looks": "Black UI, red accents. Billboard of one title at the top, rows like 'Continue Watching for <name>', 'My List', 'Trending Now'.",
             "focus": "Focus on the billboard Play first; DOWN into rows. LEFT from the first tile opens the rail.",
             "ascii": "+--+------------------------------------------+\n|o | BILLBOARD  [> Play] [More info]           |\n|Q |------------------------------------------|\n|H | Continue Watching: [t][t][t][t] ->         |\n|S | My List:           [t][t][t][t] ->         |\n|M | Trending Now:      [t][t][t][t] ->         |\n+--+------------------------------------------+"},
    "search": {"looks": "Keyboard grid on the left with the typed text above it; result posters on the right.",
               "focus": "Type with `input text`; then RIGHT moves from the keyboard into the results grid (first result top-left)."},
    "detail": {"looks": "Title logo, year, maturity, seasons count, synopsis; buttons Play/Resume, Episodes & more, My List, Rate. Backdrop on the right.",
               "focus": "Play/Resume focused first. DOWN/RIGHT reaches Episodes & more."},
    "episodes": {"looks": "Seasons listed on the left ('Season 1', 'Season 2'), episodes with thumbnails on the right, numbered.",
                 "focus": "UP/DOWN in the season list, RIGHT into episodes, UP/DOWN through episodes, OK plays."},
    "profile": {"looks": "'Who's watching?' with square avatars and names.", "focus": "The last used profile is focused; OK."},
    "player": {"looks": "Full-screen; 'Skip Intro' button bottom right during intros; 'Next Episode' near the end.", "focus": "Skip buttons are focused when shown."}},
  "ask_user_when": ["a specific profile is wanted and it isn't the focused one"],
  "sources": ["https://stackoverflow.com/questions/35556634/movie-deeplink-for-netflix-android-tv-app-com-netflix-ninja",
              "https://github.com/Hustawek/remote-control-tv", "https://ataulm.com/2018/08/18/accessibility-service.html",
              "https://www.home-assistant.io/integrations/androidtv_remote/"]},
 {"id": "prime", "label": "Prime Video", "packages": ["com.amazon.amazonvideo.livingroom"], "aliases": ["prime video", "prime", "amazon prime", "amazon"],
  "verified": False, "tree": "none",
  "justwatch": ["amazonprimevideo", "amazonprimevideowithads", "amazonminitv", "amazonmxplayer", "amazoncrunchyroll", "amazonmanoramamax"],
  "title_link": {"from": "justwatch", "package": "com.amazon.amazonvideo.livingroom", "lands_on": "detail",
                 "note": "Links are https://app.primevideo.com/detail?gti=... (amazon.com links don't open the app)."},
  "notes": ["Custom renderer: read from the screenshot.",
            "Top navigation bar (not a rail): Search magnifier, Home, Movies, TV shows, Live TV, Subscriptions, My Stuff; DOWN from it into rows.",
            "Title page: 'Resume'/'Watch now'/'Play' first; 'Episodes' and season dropdown below. Rent/Buy buttons mean it is not included - don't press them.",
            "'Watch with ads'/'Watch ad-free' choice may appear; pick the plain watch button, never a purchase."],
  "search": {"entry": ["top:Search"], "keyboard": "grid at the top/left", "typing": "input_text", "results": "rows below"},
  "buttons": {"play": ["Resume", "Watch now", "Play", "Continue watching", "Watch with Prime", "Play S", "Watch"], "episodes": ["Episodes", "Seasons"],
              "never": ["Rent", "Buy", "Subscribe", "Start your free trial", "Join Prime"], "profile_default": "focused"},
  "screens": {
    "home": {"looks": "Dark navy UI; top menu bar; hero carousel; rows with blue 'Prime' badges.", "focus": "UP from the first row reaches the top menu; LEFT/RIGHT along it.",
             "ascii": "+--------------------------------------------+\n| (Q) Home  Movies  TV shows  Live  My Stuff |\n| HERO carousel                              |\n| Continue watching: [t][t][t][t] ->          |\n| Top movies:        [t][t][t][t] ->          |\n+--------------------------------------------+"},
    "detail": {"looks": "Title, IMDb rating, year, buttons row (Resume / Play / Trailer / Watchlist), Episodes tab and 'Season N' dropdown.",
               "focus": "Primary button first; DOWN to Episodes; the season dropdown opens a list (UP/DOWN, OK)."},
    "profile": {"looks": "'Who's watching?' circles.", "focus": "Last profile focused; OK."}},
  "sources": ["https://github.com/Hustawek/remote-control-tv", "https://stackoverflow.com/questions/74414027",
              "https://community.home-assistant.io/t/android-tv-remote-app-links-deep-linking-guide/567921"]},
 {"id": "crunchyroll", "label": "Crunchyroll", "packages": ["com.crunchyroll.crunchyroid"], "aliases": ["crunchyroll", "crunchy"],
  "verified": False, "tree": "partial", "justwatch": ["crunchyroll"],
  "title_link": {"from": "justwatch", "package": "com.crunchyroll.crunchyroid", "lands_on": "detail"},
  "search_link": {"url": "https://www.crunchyroll.com/search?q=%s", "verified": False, "lands_on": "results"},
  "notes": ["Left rail (Search, Home, My Lists, Browse, Simulcast). Series page: 'Start Watching'/'Continue S1 E3', then season dropdown and episode list.",
            "Sub/Dub variants appear as separate seasons ('Season 1 (English Dub)')."],
  "buttons": {"play": ["Start Watching", "Continue", "Resume", "Play", "Watch"], "episodes": ["Episodes", "Seasons"]},
  "ask_user_when": ["sub or dub is ambiguous and the user's rule doesn't say"]},
 {"id": "disney", "label": "Disney+", "packages": ["com.disney.disneyplus"], "aliases": ["disney plus", "disney+", "disney"], "verified": False, "tree": "partial",
  "justwatch": ["disneyplus"], "title_link": {"from": "justwatch", "package": "com.disney.disneyplus", "lands_on": "detail"},
  "notes": ["In India Disney+ content is inside JioHotstar; the standalone Disney+ app is for other regions."]},
 {"id": "spotify", "label": "Spotify", "packages": ["com.spotify.tv.android"], "aliases": ["spotify"], "verified": False, "tree": "partial",
  "search_link": {"url": "spotify:search:%s", "verified": False, "space": "%20", "lands_on": "results",
                  "note": "The TV app only reacts to spotify:search: links (not track/artist links)."},
  "notes": ["Search results: Top result first; OK on a song plays it and queues similar music."],
  "sources": ["https://github.com/Hustawek/remote-control-tv"]},
 {"id": "nuvio", "label": "Nuvio", "packages": ["com.nuvio.tv", "com.nuvio.app"], "aliases": ["nuvio", "nuvio tv"], "verified": False, "tree": "full",
  "title_link": {"from": "imdb", "url_movie": "nuvio://meta?type=movie&id=%s", "url_series": "nuvio://meta?type=series&id=%s", "lands_on": "detail",
                 "note": "Nuvio's DeepLinkParser accepts nuvio://meta?type=movie|series&id=<imdb id>, nuvio://movie/<id>, nuvio://series/<id>, nuvio://tmdb/<type>/<id>."},
  "notes": ["Kotlin + Jetpack Compose + TV Material 3: the accessibility tree has real text (titles, 'Play', 'Resume S1 E3', 'Season 2').",
            "Stremio-addon based: after Play it may show a STREAM list (sources from addons) unless auto-play first stream is on; pick the first stream.",
            "Sidebar navigation on the left (Home, Search, Library, Addons, Settings); search uses a normal text box with the system keyboard (text can be set directly)."],
  "search": {"entry": ["rail:Search"], "keyboard": "system IME", "typing": "set_text", "submit": "ENTER (keyboard Done)", "results": "grid below the box"},
  "buttons": {"play": ["Resume", "Play", "Play S", "Resume S", "Next S", "Play manually"], "episodes": ["Season"], "profile_default": "focused"},
  "screens": {
    "home": {"looks": "Hero backdrop with title, Play, rows of posters ('Continue Watching', catalog rows from addons).",
             "focus": "Sidebar on the left; rows like Leanback.",
             "signature": {"text_any": ["continue watching"]}},
    "detail": {"looks": "Hero with title, buttons 'Play' / 'Resume S1 E2' / 'Next S1 E3', 'Play trailer', 'Mark as watched'; Episodes section with 'Season N' chips.",
               "focus": "Play/Resume first; DOWN into Season chips (LEFT/RIGHT), DOWN into episodes (LEFT/RIGHT), OK plays.",
               "signature": {"text_any": ["mark as watched", "play trailer"]}},
    "stream": {"looks": "List of sources with quality badges (4K, 1080p), size, addon name.", "focus": "First stream focused; OK plays."},
    "profile": {"looks": "Profile selection with avatars.", "focus": "OK on the focused/primary profile."}},
  "sources": ["https://github.com/NuvioMedia/NuvioTV (app/build.gradle.kts, DeepLinkParser.kt, strings.xml)"]},
 {"id": "stremio", "label": "Stremio", "packages": ["com.stremio.one"], "aliases": ["stremio"], "verified": False, "tree": "partial",
  "title_link": {"from": "imdb", "url_movie": "stremio:///detail/movie/%s", "url_series": "stremio:///detail/series/%s", "lands_on": "detail", "verified": False},
  "notes": ["Web-based UI on TV: partial tree. After choosing an episode a list of streams from addons appears; pick the first."]},
 {"id": "plex", "label": "Plex", "packages": ["com.plexapp.android"], "aliases": ["plex"], "verified": False, "tree": "partial",
  "notes": ["Left sidebar of libraries; search is in the sidebar."]},
 {"id": "kodi", "label": "Kodi", "packages": ["org.xbmc.kodi"], "aliases": ["kodi"], "verified": False, "tree": "none",
  "notes": ["Kodi draws everything itself (no tree). Main menu on the left; read from the screenshot."]},
 {"id": "vlc", "label": "VLC", "packages": ["org.videolan.vlc"], "aliases": ["vlc"], "verified": False, "tree": "full",
  "notes": ["Leanback browse UI (rows: Video, Audio, Browsing, Playlists). Standard Leanback focus."]},
]

STREAMING_INDIA = [
 {"id": "jiohotstar", "label": "JioHotstar", "packages": ["in.startv.hotstar", "in.startv.hotstartv", "in.startv.hotstartvonly", "in.startv.hotstar.dplus.tv"],
  "aliases": ["jiohotstar", "jio hotstar", "hotstar", "disney hotstar", "jiocinema", "jio cinema", "disney plus hotstar"],
  "verified": False, "tree": "partial", "justwatch": ["jiohotstar", "hotstar", "jiocinema", "disneyplushotstar"],
  "title_link": {"from": "justwatch", "lands_on": "detail",
                 "note": "Links are https://www.hotstar.com/in/<shows|movies>/<slug>/<id>; the app's DeeplinkActivity accepts hotstar:// and https://www.hotstar.com (seen in the phone app; TV app unverified)."},
  "notes": ["JioCinema merged into JioHotstar in 2025: 'JioCinema' means JioHotstar.",
            "Left rail of icons: My Space (profile), Search, Home, TV, Movies, Sports, Sparks, Categories. Focus in the rail expands labels.",
            "Title page: 'Watch Now'/'Watch Latest Episode'/'Continue Watching S1 E4' first; 'Seasons' tabs and episodes below. 'Subscribe to watch' means no plan - don't press.",
            "Live cricket opens straight into the player; language/feed choice may pop up."],
  "search": {"entry": ["rail:Search"], "keyboard": "grid (a-z) with Hindi/English toggle", "typing": "input_text", "results": "grid to the right/below"},
  "buttons": {"play": ["Watch Now", "Watch Latest Episode", "Continue Watching", "Resume", "Watch", "Play", "Watch First Episode", "Watch Free", "Abhi Dekhein"],
              "episodes": ["Episodes", "Seasons", "Season"], "never": ["Subscribe", "Subscribe to watch", "Upgrade", "Buy"], "profile_default": "focused"},
  "dialogs": [{"when": ["choose language", "select language", "audio language"], "press": ["Hindi", "English"], "only_if": "user rule language"}],
  "screens": {
    "home": {"looks": "Dark UI with a left icon rail, a big hero spotlight with a 'Watch Now' button, rows (Continue Watching, Latest Releases, Popular Shows, Sports).",
             "focus": "Focus starts on the hero; DOWN into rows; LEFT reaches the rail.",
             "ascii": "+--+-------------------------------------------+\n|Me| SPOTLIGHT  [Watch Now] [+]                 |\n|Q |-------------------------------------------|\n|H | Continue Watching: [t][t][t][t] ->          |\n|TV| Latest Releases:   [t][t][t][t] ->          |\n|Mv| Popular in India:  [t][t][t][t] ->          |\n+--+-------------------------------------------+"},
    "detail": {"looks": "Backdrop with title art, year/genre/language chips, 'Watch Now' or 'Watch Latest Episode' button, '+ Watchlist', seasons tabs and an episode row.",
               "focus": "Primary button first; DOWN to Seasons tabs (LEFT/RIGHT), DOWN into episodes (LEFT/RIGHT), OK plays."},
    "search": {"looks": "Letter keyboard on the left, trending searches/results on the right.", "focus": "Type then RIGHT into results."},
    "profile": {"looks": "'Who's watching?' avatars, 'Kids' profile among them.", "focus": "OK on the focused profile unless the user named one."}},
  "sources": ["https://beta.pithus.org/report/4c0b6ec31446005bebc04dd29bf68de8949f4d53bec72f4f2d9e3e1e9c9593f2",
              "https://github.com/durgesh0505/chiggi_morphe_patches", "https://apk.now/apk/jiostar-india-private-limited/hotstar-android-tv/"]},
 {"id": "zee5", "label": "ZEE5", "packages": ["com.graymatrix.did", "com.zee5.androidtv"], "aliases": ["zee5", "zee 5", "zee"],
  "verified": False, "tree": "partial", "justwatch": ["zee5"],
  "title_link": {"from": "justwatch", "lands_on": "detail"},
  "notes": ["Top menu (Home, TV Shows, Movies, Web Series, News, Live TV, Search icon). Title page: 'Watch' / 'Resume' / 'Watch Free with Ads'; 'Buy Plan' means locked - don't press."],
  "buttons": {"play": ["Watch", "Resume", "Watch Now", "Watch Free", "Play", "Continue"], "never": ["Buy Plan", "Subscribe", "Upgrade"]}},
 {"id": "sonyliv", "label": "SonyLIV", "packages": ["com.sonyliv"], "aliases": ["sonyliv", "sony liv", "sony"],
  "verified": False, "tree": "partial", "justwatch": ["sonyliv"],
  "title_link": {"from": "justwatch", "lands_on": "detail"},
  "notes": ["Media3 player. Left rail/top menu with Search. Title page: 'Watch Now'/'Resume'/'Watch Free'; seasons dropdown + episodes."],
  "buttons": {"play": ["Watch Now", "Resume", "Watch Free", "Play", "Continue Watching"], "never": ["Subscribe", "Subscribe Now"]},
  "sources": ["https://github.com/durgesh0505/chiggi_morphe_patches"]},
 {"id": "sunnxt", "label": "Sun NXT", "packages": ["com.suntv.sunnxt"], "aliases": ["sun nxt", "sunnxt"], "verified": False, "tree": "partial", "justwatch": ["sunnxt"],
  "notes": ["Top menu with Search. Title page 'Play'/'Resume'."]},
 {"id": "aha", "label": "aha", "packages": ["ahaflix.tv"], "aliases": ["aha"], "verified": False, "tree": "partial", "justwatch": ["ahavideo", "aha"],
  "notes": ["Telugu/Tamil OTT. Title page 'Play'/'Watch Now'."]},
 {"id": "jiotv", "label": "JioTV+", "packages": ["com.jio.media.jiotvplus"], "aliases": ["jiotv", "jio tv"], "verified": False, "tree": "partial",
  "notes": ["Live channels grid / EPG. 'Switch to channel X': use its search or channel number input."]},
]

SYSTEM = [
 {"id": "freemytv", "label": "Free My TV (home screen)", "packages": ["io.freemytv"], "aliases": ["home", "home screen", "free my tv"],
  "verified": False, "tree": "full", "protected": True,
  "notes": ["Syed's own home screen (his fork). NEVER disable, clear or force-stop it. HOME returns here.",
            "Rows of app banners and widgets (date/time). Apps are opened by TV Pilot with launch intents, not by browsing this screen."]},
 {"id": "tcl_launcher", "label": "TCL home / system apps", "packages": ["com.tcl.tvlauncher", "com.tcl.waterfall.overseas", "com.tcl.tv", "com.tcl.settings"],
  "verified": False, "tree": "partial", "protected": True,
  "notes": ["TCL system and bloat packages: never disable, clear, force-stop or uninstall (Syed's rule). Only read the screen."]},
 {"id": "googletv_home", "label": "Google TV home", "packages": ["com.google.android.apps.tv.launcherx", "com.google.android.tvlauncher"],
  "verified": False, "tree": "full", "protected": True,
  "notes": ["Disabled on Syed's TCL on purpose (never re-enable or touch it). On the Sony it's the home screen: top tabs For you / Movies / Shows / Apps / Library, search orb at the top left.",
            "Global search lives in Google's apps (Katniss) - TV Pilot doesn't use it, it opens Google Assistant."]},
 {"id": "katniss", "label": "Google voice search", "packages": ["com.google.android.katniss", "com.google.android.googlequicksearchbox"],
  "verified": True, "tree": "partial", "protected": True,
  "notes": ["Google's voice popup. Never modify, disable or uninstall (Syed's rule). TV Pilot only closes its popup with BACK when the user pressed the mic for TV Pilot."]},
 {"id": "settings", "label": "Android TV Settings", "packages": ["com.android.tv.settings", "com.sony.dtv.settings", "com.tcl.settings"],
  "verified": False, "tree": "full",
  "intents": {"settings": "android.settings.SETTINGS", "wifi": "android.settings.WIFI_SETTINGS", "bluetooth": "android.settings.BLUETOOTH_SETTINGS",
              "display": "android.settings.DISPLAY_SETTINGS", "sound": "android.settings.SOUND_SETTINGS", "date": "android.settings.DATE_SETTINGS",
              "apps": "android.settings.APPLICATION_SETTINGS", "accessibility": "android.settings.ACCESSIBILITY_SETTINGS",
              "developer": "android.settings.APPLICATION_DEVELOPMENT_SETTINGS", "storage": "android.settings.INTERNAL_STORAGE_SETTINGS",
              "inputs": "android.settings.INPUT_SETTINGS", "about": "android.settings.DEVICE_INFO_SETTINGS"},
  "notes": ["Settings is a vertical list (Leanback preferences) on the right side; UP/DOWN moves, OK opens, BACK goes up. Text is in the tree.",
            "Open a page directly with its intent; then find the row by its text."],
  "screens": {"home": {"looks": "A panel on the right with a vertical list of rows (icon + title + summary).", "focus": "UP/DOWN through rows; OK opens; RIGHT on a row with a switch/slider changes it."}}},
 {"id": "inputs", "label": "Inputs (HDMI)", "packages": ["com.mediatek.wwtv.tvcenter", "com.tcl.tv", "com.sony.dtv.tvx", "com.droidlogic.tvinput", "com.google.android.tv"],
  "verified": False, "tree": "partial",
  "notes": ["Switch input directly: read the input ids from `dumpsys tv_input` and open content://android.media.tv/passthrough/<input id> (VIEW). HDMI 1/2/3 are matched by label.",
            "Fallback: the TV's Inputs panel lists HDMI 1..4, AV, TV; UP/DOWN and OK."]},
]

EVALS = {"rulebook_version": VERSION, "evals": [
  {"id": "vol_up", "command": "volume up", "check": "none"},
  {"id": "mute", "command": "mute", "check": "none"},
  {"id": "yt_search", "command": "search lofi hip hop on YouTube", "check": "app:youtube"},
  {"id": "yt_play", "command": "play Dhruv Rathee's latest video on YouTube", "check": "playing"},
  {"id": "yt_song", "command": "play Arijit Singh Kesariya on YouTube", "check": "playing"},
  {"id": "nf_title", "command": "open Stranger Things on Netflix", "check": "screen:detail"},
  {"id": "nf_play", "command": "play Kota Factory on Netflix", "check": "playing"},
  {"id": "nf_episode", "command": "play season 2 episode 3 of Stranger Things on Netflix", "check": "playing"},
  {"id": "prime_title", "command": "open Panchayat on Prime Video", "check": "screen:detail"},
  {"id": "prime_play", "command": "play Mirzapur on Prime Video", "check": "playing"},
  {"id": "hs_title", "command": "open The Night Manager on JioHotstar", "check": "screen:detail"},
  {"id": "hs_play", "command": "play Aarya on JioHotstar", "check": "playing"},
  {"id": "cr_play", "command": "play One Piece on Crunchyroll", "check": "playing"},
  {"id": "nuvio_play", "command": "play Breaking Bad on Nuvio", "check": "playing"},
  {"id": "any_app", "command": "play Squid Game", "check": "playing"},
  {"id": "pause", "command": "pause", "check": "none"},
  {"id": "home", "command": "go home", "check": "none"},
  {"id": "settings_wifi", "command": "open wifi settings", "check": "app:settings"},
  {"id": "input_hdmi1", "command": "switch to HDMI 1", "check": "input"},
  {"id": "back_home", "command": "go back", "check": "none"}]}

def write(name, obj):
    os.makedirs(OUT, exist_ok=True)
    with open(os.path.join(OUT, name), "w") as f:
        json.dump(obj, f, indent=1, ensure_ascii=False)

write("00_generic.json", {"rulebook_version": VERSION, "apps": [GENERIC]})
write("10_streaming_global.json", {"rulebook_version": VERSION, "apps": STREAMING_GLOBAL})
write("20_streaming_india.json", {"rulebook_version": VERSION, "apps": STREAMING_INDIA})
write("30_system.json", {"rulebook_version": VERSION, "apps": SYSTEM})
write("evals.json", EVALS)
print("rulebook", VERSION, "->", os.path.abspath(OUT))
