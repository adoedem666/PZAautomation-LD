# PZAautomation LD (LDPlayer 9 + root)

Keyboard version of PZAautomation for **LDPlayer 9 with root**. A small root helper writes the key presses straight into LDPlayer's keyboard device (`/dev/input/eventN`), exactly like a real key press. Your PC keyboard and mouse stay free, and LDPlayer does not need to be the active window. Because everything is keyboard, Roblox stays in its PC layout.

The touch version for normal phones is the separate PZAautomation app.

| Feature | What it does | Default |
|---|---|---|
| **Enter** | Watches one small spot (**E**) on the Enter Bunker button. When it shows your color, it waits a moment and presses the key **once**. When the color is gone and comes back, it is a new bunker. | **F**, wait 150 ms, press 100 ms |
| **Walk** | Holds 1-4 keys non-stop (W + D = diagonal). | **W** |
| **Hold** | Holds 1-5 keys non-stop. | pick keys |
| **Tap** | Taps 1-5 keys again and again, one by one or all together. Keys that Walk or Hold keep down are skipped. | every 200 ms, press 80 ms |

If you press and release a key yourself that Walk or Hold keeps down, it is pressed again at once.

## Setup

1. LDPlayer: **Settings > Other settings > Root permission: On**, restart LDPlayer.
2. Install the APK (it installs over an older one and keeps your settings), open **PZAautomation LD**, tap **Turn on root** and allow it. Root also allows screen capture and drawing over other apps, so there are no questions after this.
3. Tap **Start** and open Roblox. The panel appears.
4. Panel > **Place E / color**: drag **E** so its little window is on plain green of the Enter Bunker button, not on a letter. Tap **Done**. The green is set already. If Enter doesn't react, tap **Pick color** there while Enter Bunker is showing.
5. Tap the cards to turn things on.

Keep the panel off E while playing, or it covers the button.

## Panel

- Tap the left side of a card to turn it on or off. Tap a **key** to change or remove it, **[+]** to add one.
- **Times (ms)**: all times, and how Tap works.
- **—** shrinks the panel to a small bar, the round **⌄** button opens it again. **✕** stops everything (tap it twice within 3 seconds).

## Times

| Setting | What it does | Default |
|---|---|---|
| Enter: wait before key | The game ignores a key that comes right when the button shows up, and then only the second press works. If the log says `F 2x`, go higher. If it always says `F 1x`, try lower: that gets you in sooner. | 150 ms |
| Enter: press length | How long the key is pressed | 100 ms |
| Enter: press again after | Only when the button is still there after the key. A new bunker never waits for this. Too short can take you out again. | 600 ms |
| Tap: every / press length | Time from one tap to the next, and how long each presses | 200 / 80 ms |

## How Enter works

It looks at a spot of about 10 dp under E in a small copy of the screen (480 px), at every new picture. At least 60 % of the spot must be close to the picked color (red, green and blue each at most 40 away). After the key it waits until the color is gone: two pictures in a row and at least 0.1 s, not counting the first 0.2 s after the press. The log line `Color gone +380 ms after it showed` is the real moment the color disappeared. The screen is only copied while Enter is on, and no picture is saved or sent anywhere.

Up to 1.3.7 Enter counted bright green in a yellow box, or compared it with saved samples. After the update E starts on the left part of that box.

## Build

GitHub Actions builds the APK on every push (artifact **PZAautomation-LD-apk**), always signed with the same key.
