# PZAautomation LD (LDPlayer 9 + root)

Keyboard version of PZAautomation for **LDPlayer 9 with root**. A small root helper writes the key presses straight into LDPlayer's keyboard device (`/dev/input/eventN`), exactly like a real key press. Your PC keyboard and mouse stay free, and LDPlayer does not need to be the active window (only the hotkey needs that). Because everything is keyboard, Roblox stays in its PC layout.

The touch version for normal phones is the separate PZAautomation app.

| Feature | What it does | Default |
|---|---|---|
| **Enter** | Watches one small spot (**E**) on the Enter Bunker button. When it shows your color, it waits a moment and presses the key **once**. When the color is gone and comes back, it is a new bunker. | **F**, wait 150 ms, press 100 ms |
| **Walk** | Holds 1-4 keys non-stop (W + D = diagonal). | **W** |
| **Hold** | Holds 1-5 keys non-stop. | pick keys |
| **Tap** | Taps 1-5 keys again and again, one by one or all together. Keys that Walk or Hold keep down are skipped. | every 200 ms, press 80 ms |
| **Revive** | Clicks Revive once when LAST STAND shows, a few times at most. See [Revive](#revive). | off, wait 1 s, 3 revives |
| **Raid** | Plays raids by itself: clicks Raid Again, waits for your friends, walks to the middle and fights there. It has its own keys. See [Raid mode](#raid-mode). | |

If you press and release a key yourself that Walk or Hold keeps down, it is pressed again at once. The same happens after you press Alt, because the game forgets the held keys then.

## Setup

1. LDPlayer: **Settings > Other settings > Root permission: On**, restart LDPlayer.
2. Install the APK (it installs over an older one and keeps your settings), open **PZAautomation LD**, tap **Turn on root** and allow it. Root also allows screen capture and drawing over other apps, so there are no questions after this.
3. Tap **Start** and open Roblox. The panel appears.
4. Panel > **Enter Bunker spot**: drag **E** so its little window is on plain green of the Enter Bunker button, not on a letter. Tap **Done**. The green is set already. If Enter doesn't react, tap **Pick color** there while Enter Bunker is showing.
5. Tap the cards to turn things on.

Keep the panel off E while playing, or it covers the button.

## Panel

- **Normal | Raid** at the top chooses the mode. Switching turns everything off first.
- **Preset 1 / 2 / 3**: Normal and Raid each have their own three. A preset of Normal has its own Walk, Hold and Tap keys, and which cards the hotkey uses. The Enter key and its spot (E), the hotkey and **Times** are the same for all. Switching turns everything off first.
- The **blue key** at the end of a card is your hotkey: blue = it turns this card on and off, only an outline = it doesn't. Tap it to change that.
- Tap the left side of a card to turn it on or off. The arrow on **Revive** opens its settings. Tap a **key** to change or remove it, **[+]** to add one.
- **Times**: all times, and how Tap works. Hold **−** or **+** down to go on quickly.
- **—** shrinks the panel to a small bar, the round **⌄** button opens it again. **✕** stops everything (tap it twice within 3 seconds).

## Revive

When the whole squad is down, the game shows LAST STAND with a countdown, a green **Revive** button and a grey **Give up** button. With Revive on, the app clicks Revive once and then waits until that screen is gone.

- **Every click costs tickets.** The app can't read the price, so it counts its clicks: **Revives at most** (3 at first). Then it stops clicking and its button turns orange, until you turn Revive off and on again. ✕ and changing the preset or mode turn it off too.
- **Wait before the click** (1 s at first): with friends you can set it longer, so that someone else can revive first.
- It only clicks when the green of Revive is under **C** and the grey of Give up is under **G** at the same time, twice in a row. Enter Bunker has no Give up button, so it is never mixed up. **Set** on the card places both: while LAST STAND is showing, drag C onto plain green (it clicks there) and G onto plain grey, not on a letter. Until you do that, it uses the places where the buttons usually are.
- If Revive is still there 4 seconds after the click, it isn't clicked again. The card turns orange and says so.
- It never clicks? The log says `Revive: green under C, but G is on ...` or the other way around when only one of the two is right.

Revive belongs to Normal. The hotkey doesn't turn it on or off, and its settings are the same for all presets.

## Hotkey

One key (**0** at first) turns on every card with the blue key. When one of them is on already, it turns all of them off. In Raid mode it turns Raid on and off. Change it or switch it off in the app under **Hotkey**.

It only works while LDPlayer is the active window. The game gets the key too, and it also reacts while you type in the chat, so choose a key you don't need.

## Raid mode

Raid has its own keys and its own three presets. Nothing you change here changes Normal, and the other way around. Only the Enter key, its spot (E), its times and Tap's press length are shared.

The panel shows the four steps in the order they happen. Tap one to change it. While Raid is on, the step it is doing is green, and a finished one has a ✓.

| Step | What happens | Settings |
|---|---|---|
| 1. Click Raid Again | The green button (R) is clicked once. With friends it turns yellow (`Ready 1/3`): Raid waits and doesn't click it. When the button is gone, the raid has started. | where the button is, wait before walking (3 s at first) |
| 2. Walk to the middle | Holds one key. No skills until then. | key (**D**), how long (2 s at first), **Test walk** |
| 3. Fight in the middle | Hold, Tap and Enter | keys, tap speed, Enter on or off |
| 4. Upgrade weapon | After the first bunker you got into (without Enter right away), presses one key a few times | key (**V**), how many times (4 at first, 0 = never), how often |

To set it up, open step 1 while the RAID FAILED screen is showing and put **R** onto plain green of Raid Again, in its lower half: after a win the button sits a little lower. Then stand where the raid starts and use **Test walk** until you stop in the middle.

When you turn Raid on and Raid Again isn't showing, it asks **Where are you now?** On the H = it walks first. In the middle = it fights right away.

If the button is still green 4 seconds after the click, it clicks again. After three clicks that did nothing it turns orange. R is looked at about twice a second and must show the same twice in a row. The rest is time: Raid doesn't see where you are, and it doesn't walk back when you are pushed away.

The small bar only has one button then: green = on and working, orange = it needs something, grey = off.

## Times

| Setting | What it does | Default |
|---|---|---|
| Enter: wait before key | The game ignores a key that comes right when the button shows up, and then only the second press works. If the log says `F 2x`, go higher. If it always says `F 1x`, try lower: that gets you in sooner. | 150 ms |
| Enter: press length | How long the key is pressed | 100 ms |
| Enter: press again after | Only when the button is still there after the key. A new bunker never waits for this. Too short can take you out again. | 600 ms |
| Tap: every / press length | Time from one tap to the next, and how long each presses | 200 / 80 ms |

## How Enter works

It looks at a spot of about 10 dp under E in a small copy of the screen (480 px), at every new picture. At least 60 % of the spot must be close to the picked color (red, green and blue each at most 40 away). After the key it waits until the color is gone: two pictures in a row and at least 0.1 s, not counting the first 0.2 s after the press. The log line `Color gone +380 ms after it showed` is the real moment the color disappeared. The screen is only copied while Enter, Revive or Raid is on, and no picture is saved or sent anywhere.

Up to 1.3.7 Enter counted bright green in a yellow box, or compared it with saved samples. After the update E starts on the left part of that box.

## Build

GitHub Actions builds the APK on every push (artifact **PZAautomation-LD-apk**), always signed with the same key.
