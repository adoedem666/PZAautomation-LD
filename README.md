# PZAautomation LD (LDPlayer 9 + root)

Keyboard version of PZAautomation for **LDPlayer 9 with root**. Key presses are written by a small root helper straight into LDPlayer's keyboard device (`/dev/input/eventN`), exactly like a real key press (a "through Android" fallback can be switched on in the app): your PC keyboard and mouse are never used, and LDPlayer does not need to be the active window. Because everything is keyboard, Roblox stays in its PC layout and never flips between touch and PC.

The touch version for normal phones is the separate PZAautomation app.

| Feature | What it does | Default |
|---|---|---|
| **Auto Enter Bunker** | Watches a yellow box. The first frame the box is bright green enough (the Enter Bunker button showing), it presses the key: no waiting for a match. Waits a cooldown after every press so it can't bounce you back out. Optional: match against saved **Enter** / **Revive** samples instead (slower; only needed if something else green shows in the box). | **F**, 100 ms press, 1000 ms cooldown, checks every new screen frame |
| **Walk** | Holds 1–4 keys non-stop (W + D = diagonal). | **W** |
| **Auto hold** | Holds 1–5 keys non-stop. | pick keys |
| **Auto tap** | Taps 1–5 keys every N ms, one after another or all at once. Keys being held by Walk / Hold are skipped. | 200 ms, 80 ms press |

Option: Walk / Hold **keep going inside the bunker** or **let go** while the red Exit Bunker button is visible.

## Setup

1. LDPlayer: **Settings → Other → Root permission: On**, restart LDPlayer.
2. Install the APK, open **PZAautomation LD**, tap **Aktifkan root** and allow it. Root also gives the app screen-capture and draw-over permission, so there are no permission dialogs after this.
3. Tap **Mulai** and open Roblox. The floating panel appears.
4. Panel → **Atur kotak**: put the yellow box over where Enter Bunker shows, **Selesai**.
5. Optional, only with sample matching turned on in the app: when Enter Bunker shows inside the box tap **Simpan Enter**, and on the death screen **Simpan Revive**.
6. Tap the cards to turn features on.

## Panel

- Each card: tap the left side to turn it on/off. Tap a **key badge** to change or remove it, **[+]** to add one (an on-screen key picker opens; keys already in use are green).
- **▸ Atur waktu (ms)**: live − / + for Enter press length and cooldown, auto tap interval and press length, and the auto tap mode.
- **—** shrinks the panel to a small bar: tap **Enter / Walk / Hold / Tap** to toggle, the round **⌄** button to open the panel, drag **⠇** to move. **✕** stops everything (tap it twice within 3 seconds).
- The app shows a setup checklist, status, a **Test key** button, the box preview with match %, and the log.

## Build

GitHub Actions builds the APK on every push (artifact **PZAautomation-LD-apk**).
