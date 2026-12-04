# HomeHub — your TV launcher + home network dashboard

Two projects, both set up from your PC.

**Already on your GitHub (private):**
- TV app, built and ready to download: https://github.com/Alotananah2/glass-tv/releases/tag/latest → `GlassTV.apk`
- PC dashboard: https://github.com/Alotananah2/home-hub → green **Code** button → **Download ZIP**

```
HomeHub/
├─ tv-launcher/   → "Glass TV": a new home screen for your TCL TV (Android app)
└─ home-hub/      → "Home Hub": runs on your PC, scans your Wi-Fi, 3D house, AI
```

---

## Part 1 — Home Hub (on your PC)

### What it does
- Checks your Wi-Fi network every minute and finds every device (phones, TV, PS5…)
- Remembers when each device went online or offline (keeps 14 days of history)
- Checks your internet every 15 seconds (ping, lost packets)
- Website at `http://localhost:8780` with 5 pages:
  - **Digital twin**: 3D view of your apartment with a green or red dot for each device
  - **Network map**: the router in the middle with every device around it
  - **Devices**: a card for each device with ping, % of the last 24 h it was online, and CPU/RAM where available
  - **AI analyst**: ask "which device keeps disconnecting?" and get answers from live data
  - **Activity**: internet ping graph and a list of what happened
- Sends a small summary to the TV launcher (for example "14 online · 23 ms")

### Install
1. Install **Python** from the Microsoft Store (search "Python 3.12"). Free.
2. Download Home Hub (link at the top), unzip it somewhere it can stay, e.g. `C:\HomeHub\home-hub`.
3. Double-click **start.bat**.
4. Windows Firewall will ask: tick **Private networks**, then **Allow**. (The TV needs this to connect.)
5. Open `http://localhost:8780`. The first scan takes about 30 seconds.
6. The black window shows a line like `On TV / phone: http://192.168.3.20:8780`. Write that address down; the TV needs it.
7. Optional: double-click **autostart.bat** so Home Hub starts every time you log in to Windows.

### Make it yours
- **Name your devices**: on the Devices page, click a card, give it a name, type and room. Tick "Important" for anything you want a TV alert about when it goes offline.
- **Your apartment layout**: on the Digital twin page, click *Edit floor plan*. Rooms are rectangles in metres. The starting layout is a guess: change the names and sizes to match your home.
- **Place a device exactly**: select it, click *Place on map*, then click the spot in the 3D house.
- **TV wallpaper from your PC**: put a photo named `wallpaper.jpg` in `home-hub\data\`.

### If your PC feels slow
In `config.json`: raise `"full_sweep_every_minutes"` (how often all 254 addresses are checked; known devices are still checked every minute) or lower `"ping_workers"`.

### Turning on the AI (free, no card)
Open `config.json` (it appears after the first run). Under `"ai"`, choose one:

| Option | What to put in config.json | Notes |
|---|---|---|
| Built-in | `"provider": "none"` | Works now. Gives a simple summary only |
| Groq | `"provider": "openai"`, paste the key in `"openai_api_key"` | Free key at console.groq.com, no card |
| Gemini | `"provider": "gemini"`, paste the key in `"gemini_api_key"` | Free key at aistudio.google.com |
| Ollama | `"provider": "ollama"` | Runs on your own PC. Probably too slow for your PC |

You can also change `"name"` to rename the AI. Restart start.bat after you edit the file.

### Optional: CPU/RAM from other computers
On your Fedora machine: `pip install psutil`, then `python agent.py http://<hub address>:8780`

---

## Part 2 — Glass TV launcher (TCL TV)

### What it does
- Large clock and date over a mountain-lake wallpaper that slowly moves
- A row of your favourite apps, plus buttons for All apps, Wi-Fi, Screensaver, Home Hub, Settings and TV settings
- Controlled with the TV remote's arrow and OK buttons; Back returns home
- Settings: favourites, 24-hour time, seconds, motion, screensaver timer, 4 wallpapers (or your own photo from the PC), Home Hub address
- Shows the Home Hub summary at the top right, and can open the whole dashboard on the TV

### Step A — get the APK
It's already built. Download `GlassTV.apk` from https://github.com/Alotananah2/glass-tv/releases/tag/latest
(Every time the `glass-tv` repo changes, GitHub Actions builds a new APK and replaces it there by itself.)

### Step B — install on the TV from your PC
1. On the TV: **Settings → System → About**, then press OK on **Build** 7 times. Developer mode is now on.
2. **Settings → System → Developer options**: turn on **USB debugging** (on some TCL TVs it's called *ADB debugging* or *Network debugging*).
3. Find the TV's IP address: **Settings → Network & Internet → (your Wi-Fi)**.
4. On the PC, download **Platform Tools** from Google (search "android platform tools windows") and unzip it.
5. In that folder, type `cmd` in the address bar and press Enter, then run:
   ```
   adb connect 192.168.3.XX:5555
   adb install GlassTV.apk
   ```
   The TV shows "Allow USB debugging?". Tick *Always allow* and choose OK.
6. Glass TV is now in your TV's apps. Open it, go to **Settings → Home Hub**, and type the address from Part 1.

### Step C — make it the real home screen (optional, can be undone)
Google TV doesn't let you pick a different home screen in Settings. With adb you can switch the TCL home screen off:
```
adb shell pm disable-user --user 0 com.google.android.apps.tv.launcherx
```
Now pressing Home opens Glass TV. **To undo:**
```
adb shell pm enable com.google.android.apps.tv.launcherx
```
⚠️ Do Step C only after Glass TV works properly. If your TV uses a different launcher, find its name with
`adb shell cmd package resolve-activity -c android.intent.category.HOME -a android.intent.action.MAIN`
