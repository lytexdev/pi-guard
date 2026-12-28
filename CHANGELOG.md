# Changelog

All notable changes are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Fixed

- Phone app, VPN that sometimes did not work or kept connecting:
  - After one failed attempt, for example while changing networks or after a restart without internet, the app gave up
    although the VPN was wanted. It now stays at it until someone disconnects.
  - A dead tunnel was only noticed after three minutes. The app looks when the network changes, when the screen comes
    on, or when nothing comes back, and leaves a tunnel that works alone.
  - After a restart of the app the Pi refused it for up to 215 seconds, because only the app's memory held the last
    quantum-resistant key. It is kept encrypted now, for the few minutes it is valid, as on computers.
  - The tunnel was replaced before the Pi had confirmed a new key; if that last packet got lost, both had different keys.
  - *Connect automatically* mistook the app's own tunnel for a new network, and connected again right after
    *Disconnect*. It now waits until the phone was home again.
  - While home does not answer, the app tries less and less often instead of restarting the tunnel every 12 seconds.
    In a Wi-Fi it also tries the Pi's own address, for routers that do not lead back in from inside.
  - Once the login was removed in the dashboard, the tunnel stayed up without an access, and the phone had no internet.

### Security

- *Connect automatically* checks pi-guard's certificate before it believes the phone is home. Before, any network with a
  device answering like pi-guard could keep the VPN off.
- Desktop app: `tar`, `cross-spawn`, `minimatch` and `semver`, used only for building it, are at versions without known
  vulnerabilities.

### Fixed

- The round accessibility button covered *More* in the tab bar between 800 and 860 pixels (tablets, phones lying
  down); the floating buttons now sit above the tab bar and the phone's gesture bar wherever the tab bar shows.
- *Devices & cameras* showed *Detection* twice and two sections called *Sound*; the switches are *Recording and
  playing sound* now. On Computer-Connect the play button touched the volume row, and *Send* showed before a file
  was chosen.

- In the phone app (and any narrow screen) computers on the Server and Computer-Connect pages squeezed their name into
  a column one letter wide next to the buttons; Docker containers and SSH commands too. They are cards now, the
  buttons wrap below the name. The player choice no longer pushes the title aside, and the volume bar shows.
- A valid household code was refused as "not a valid code" when the public address was entered as a URL
  (`https://name`): the code then held `wss://https://…`. The setting keeps only the name now, and a Pi checks each
  code it makes before showing it.
- Messages of password dialogs (wrong password, refused code, saved) were hidden behind the dialog and only showed
  after closing it; they appear above it now.
- Signal with the owner's own number answered its own answers, which came back as Note to Self, in a loop. Copies of
  its own messages are skipped now, and with commands off Signal answers nothing at all, not even a hint.
- *Manage* of a computer in the Server add-on showed only red *unknown command* errors: the agent there was 0.3.0 and
  never updated, because release builds said the crate's version instead of the release's, so each update refused
  itself (*the new version does not run here*). Release builds carry the release version now, and the dashboard says
  that the agent is too old and how to update it, instead of the raw error.
- The support page showed the example lines for the env file next to the real contact; only while nobody is set now.

- *Update now* failed with a server error on freshly installed Pis, and the automatic update with PermissionError:
  `install.sh` made `/var/lib/pi-guard/update` as root before pi-guard ever ran. The update job now makes that folder
  for pi-guard and hands back one made as root; the button says what to do instead of a server error. The update also
  compares the release with the installed commit, so a `git pull` by hand no longer looks up to date.


- The security check said *ok* for a check whose command timed out, and one crashing step in the root job lost the
  whole report (pi-guard then waited 30 minutes for nothing). Each step now runs on its own; unfinished ones say
  *unknown* with the reason. The progress follows the root job's real step, a firewall needs a dropping *input* chain
  (or firewalld), and a Pi without an SSH server is fine.
- The AI review's progress ticked on a timer; it now shows the server's real stage.

### Added

- *Stop ringing* for phones (Find devices) and computers (Computer-Connect); a computer rings up to 30 seconds now.
- Computer-Connect has lock, sleep, restart and shut down, with the same two confirmations as the Server page.

- Desktop app (Linux): *Connect this computer (agent)* installs the signed agent from the Pi through `pkexec`, adds the
  computer in the dashboard and switches on the chosen Computer-Connect parts, without copying a token.
- A setup step **Apps**: a download link with a QR code for the phone, what the Pi offers and how to connect.
- *Update now* shows the update's real steps (check, install, restart, done) and waits through the restart; *Check
  for updates* shows its result. The System page opens with a ring of the checks, vital numbers and cards.

- **Computer-Connect** (was *Remote commands*): media remote, sending files (through the Pi, never kept), ringing
  and texts for computers with the agent, each part allowed on the computer (`CONNECT`, `CONNECT_USER`) and run in
  that person's session. Agent 0.5.

- **Find devices**: one page in the navigation for every phone with the app (ring, vibrate only, place, lost and
  found), also in the tutorial; *Vibrate* needs app 1.18.

- Settings: *Detection* and the sound switches moved into *Devices & cameras*, wake words and the talk button onto the
  AI assistant's page; new sections **System** (health and updates) and **Network** (router, Pi-hole, VPN, DNS).
- *Pin to navigation* on every add-on's own page; pinned add-ons also show under *More* on phones, with their icon.
- **Cloudflare DDNS** and **Tailscale** are add-ons of their own. The Tailscale page shows its state, addresses and
  setup; its switch says whether pi-guard counts Tailscale as the home's VPN. pi-guard never installs it.
- *Set up the router* for any router: FRITZ!Box, Vodafone Station, EasyBox, Speedport, o2 HomeBox and others, and what
  to do without a public IPv4 address (DS-Lite, CGNAT).

- *Logs → AI look*: the assistant reads warnings, errors and recent audit entries and answers with a rating and
  findings by severity.
- The AI review of the security check runs in the background and keeps its result, with an overall rating, steps by
  priority and the check each is about.

- Another VPN (Tailscale, ZeroTier, NetBird) on the Pi is recognised: with pi-guard's WireGuard off, *Network → VPN*
  says so, marks the WireGuard ways, AmneziaWG and post-quantum keys as not needed, and offers to switch AmneziaWG off.
- The phone app follows the dashboard's theme, high contrast included, on its own screens and the system bars.
- Wrong passwords in confirmation dialogs are limited like the login (five a minute per person and address), and
  count towards the ban of an address.
- Alarms in the app only: the phone app and browser push have their own delivery setting, like the messengers, at
  the top of the notification staircase. With messengers on *emergencies only*, they carry just the second line,
  escalations and SOS. Browser push can be switched on there, and SOS and emergency notes reach admins by push too.
- Cloudflare dynamic DNS: a name such as `home.example.org` follows the home's public address (IPv4, optionally the
  Pi's IPv6), checked every five minutes; the VPN and linked households use it unless another address is set. Under
  *Network → VPN*, with *Update now* and a check under *System → Health*.
- *Connect me as admin* for Discord and Signal: a one-time code sent to the bot makes the sender an admin, no ID to
  look up.

### Changed

- Network analysis is no add-on any more: it is part of the Network page whenever Pi-hole runs. The Pi-hole and DDNS
  fields under *Settings → Network* only show while their add-on is on.

- *Home* and *Away* on the overview are larger, and the chosen one is filled and ticked.
- The AI assistant answers only in the dashboard, the apps and to the wake phrase, never in a messenger: plain text
  in a chat is no question for it any more, and `/frage` and `/wetter` say where to ask.
- Discord, Signal and WhatsApp no longer need an admin list in the env file when the dashboard is on.

### Fixed

- The second line was skipped on a messenger set to *emergencies only*; it is an emergency now, as are the notes
  about it. An alarm that went only by browser push was not counted as open, so nobody was escalated to.
- Large text squeezed the words of events beside their picture and button; rows wrap now, chart labels are larger,
  the tab bar shortens its labels, and the accessibility text size works together with *large text* (it did nothing).
- Fullscreen of the live camera did nothing on an iPhone and in the phone app; there it fills the window now.
- Without a USB speaker, `pi-guard config init` chose HDMI as the speaker, and pi-guard offered talking and an alarm
  that went nowhere; it now leaves the speaker empty, and listening, recordings with sound and voice control work.

## [0.1.0] - unreleased

First release.

### Added

- Continuous recording to fragmented MP4 segments from USB (V4L2) cameras,
  using camera H.264, the Raspberry Pi hardware encoder or libx264; one FFmpeg
  process per camera also provides motion frames and snapshots.
- Retention by age, event-only recording, buffer-only cameras and deletion of
  the oldest recordings under disk pressure.
- Camera watchdog with automatic reconnection and disconnect/reconnect alerts.
- Motion detection with zones, schedules, sensitivity, minimum area and
  duration, and light-change suppression.
- Optional person detection (HOG, YuNet) and opt-in face recognition (SFace)
  with consent confirmation and a separate biometric store.
- HOME/AWAY modes with timed manual overrides and automatic presence detection
  (neighbour table, FRITZ!Box TR-064) that reports UNKNOWN instead of guessing.
- Alert rules per event type: modes, priority, recipients, cooldown, quiet
  hours, attachments, hourly cap, retries.
- Telegram bot with Simple and Advanced views, English and German, aliases,
  invitations and roles; optional Signal via signal-cli.
- Optional audio: bounded microphone clips, speaker playback of built-in,
  saved and uploaded sounds, volume limit, quiet hours.
- Optional MQTT bridge with Home Assistant discovery.
- CLI: `doctor`, `status`, `health`, `cameras`, `mode`, `logs`, `config`,
  `audio`, `telegram`, `signal`, `presence`, `models`, `faces`.
- Native installer, update and uninstall scripts, hardened systemd unit,
  optional Docker Compose deployment.
