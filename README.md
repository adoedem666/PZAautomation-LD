# PZAautomationKeyboard (phone, no root)

Presses **keyboard keys** in Roblox on your phone. No finger stays on the screen, so no touch can get stuck on a button, and you can touch the game while it runs. (Only Raid taps the screen: once, on Raid Again. The cursor is a mouse, not a finger.) It is the LDPlayer version made for normal phones (Android 11 and up), and a separate app: it can be installed next to the touch version PZAautomation.

It needs **[Shizuku](https://shizuku.rikka.app/)** (free, no root). Android doesn't let a normal app press keys in another app. Shizuku may start a small helper that can.

| Feature | What it does | Default |
|---|---|---|
| **Enter** | Watches one small spot (**E**) on the Enter Bunker button. When it shows your color, it waits a moment and presses the key **once**. When the color is gone and comes back, it is a new bunker. | **F**, wait 150 ms, press 100 ms |
| **Walk** | Holds 1-4 keys non-stop (W + D = diagonal). | **W** |
| **Hold** | Holds 1-5 keys non-stop. | **Q** |
| **Tap** | Taps 1-5 keys again and again, one by one or all together. Keys that Walk or Hold keep down are skipped. | every 200 ms, press 80 ms |
| **Raid** | Plays raids by itself: taps Raid Again, waits for your friends, walks to the middle and fights there. It has its own keys. See [Raid mode](#raid-mode). | |
| **Cursor** | A mouse cursor with a touchpad over the game, for aiming. Works next to everything else. Needs Android 14 or newer. See [Cursor](#cursor). | speed 150 % |

## Setup

1. Install **Shizuku** from the Play Store, open it and choose **Start via Wireless debugging**: Pairing (only the first time), then Start. It has to be started again after every restart of the phone.
2. Install the APK, open **PZAautomationKeyboard** and tap **Allow in Shizuku**.
3. Tap **Test the keyboard**. It should say that F arrived. Then your phone accepts the virtual keyboard.
4. **Allow display over other apps**. If the switch is grey: App info > ⋮ menu > *Allow restricted settings*.
5. Tap **Show the panel over the game** and open Roblox.
6. Panel > **Enter Bunker spot**: drag **E** so its little window is on plain green of the Enter Bunker button, not on a letter. Tap **Done**. The green is set already. If Enter doesn't react, tap **Pick color** there while Enter Bunker is showing.
7. Tap the cards to turn things on. The first time you turn Enter or Raid on, Android asks what to record: choose **A single app**, then **Roblox**.

## Good to know

- The keyboard is plugged in when you turn the first thing on, and stays in until you press **✕**. The first tap takes about 2 seconds (Android and Roblox have to notice the keyboard), after that everything reacts at once.
- The game hides its touch buttons when it sees a keyboard. To get them back: press **✕**, then close the game and open it again.
- Keys only go to Roblox. When you open the notifications or another app, all keys go up within about half a second, and down again when you are back. (Advanced > *Only press keys in Roblox*)
- Press **✕** before you type in the chat. Otherwise the letters of Hold, Walk and Tap end up there, and the phone may not show its own on-screen keyboard.
- When the app or the helper stops for any reason, Linux removes the keyboard, and that lifts all keys.

## Panel

- **Normal | Raid** at the top chooses the mode. Switching turns everything off first.
- **Preset 1 / 2 / 3**: Normal and Raid each have their own three. A preset of Normal has its own Walk, Hold and Tap keys. The Enter key, its spot (E) and **Times** are the same for all. The keys from before 1.2 are preset 1. Switching turns everything off first.
- Tap the left side of a card to turn it on or off. Tap a **key** to change or remove it, **[+]** to add one.
- **Times**: all times, and how Tap works. Hold **−** or **+** down to go on quickly.
- The **arrow** turns the cursor on or off, also on the small bar.
- **—** shrinks the panel to a small bar, the round **⌄** button opens it again. **✕** stops everything (tap it twice within 3 seconds).

## Raid mode

Raid has its own keys and its own three presets. Nothing you change here changes Normal, and the other way around. Only the Enter key, its spot (E), its times and Tap's press length are shared.

The panel shows the four steps in the order they happen. Tap one to change it. While Raid is on, the step it is doing is green, and a finished one has a ✓.

| Step | What happens | Settings |
|---|---|---|
| 1. Click Raid Again | The green button (R) is tapped once. With friends it turns yellow (`Ready 1/3`): Raid waits and doesn't tap it. When the button is gone, the raid has started. | where the button is, wait before walking (3 s at first) |
| 2. Walk to the middle | Holds one key. No skills until then. | key (**D**), how long (2 s at first), **Test walk** |
| 3. Fight in the middle | Hold, Tap and Enter | keys, tap speed, Enter on or off |
| 4. Upgrade weapon | After the first bunker you got into (without Enter right away), presses one key a few times | key (**V**), how many times (4 at first, 0 = never), how often |

To set it up, open step 1 while the RAID FAILED screen is showing and put **R** onto plain green of Raid Again, in its lower half: after a win the button sits a little lower. Then stand where the raid starts and use **Test walk** until you stop in the middle.

When you turn Raid on and Raid Again isn't showing, it asks **Where are you now?** On the H = it walks first. In the middle = it fights right away. It also asks when you left the game before the character was in the middle, because then the walk is lost. When you leave during the fight, it just goes on once you are back.

If the button is still green 4 seconds after the tap, it taps again. After three taps that did nothing it turns orange. R is looked at about twice a second and must show the same twice in a row. The rest is time: Raid doesn't see where you are, and it doesn't walk back when you are pushed away.

The log says `The tap was refused`? On Xiaomi, turn on **USB debugging (Security settings)** in Developer options and start Shizuku again.

## Cursor

Tap the **arrow** on the panel or on the small bar. The phone then has a mouse, and a touchpad comes up over the game.

- **Slide** on the touchpad to move the cursor. It goes farther when you slide fast, and exactly when you slide slowly. A finger that rests a moment first moves it from the first pixel on.
- **Tap** the touchpad: one click. Hold the round **Click** button: the mouse button stays down, and you can aim with the other thumb meanwhile.
- Drag the touchpad and the Click button by their dots. The two sliders on the touchpad open its settings: speed, size, and Click button on or off.
- The touchpad is only there while Roblox is in front. While the big panel lies where the Click button is, the button waits until the panel is small again.
- Android shows no cursor while nothing moves it after a touch. It is still at the same place and comes back with the next move.
- When you move the cursor, Android ends the touch of a finger that is on the game itself (like on its joystick). So walk with **Walk**, or move the thumbs one after the other.
- **Android 13 and older** end every touch when a mouse moves, also the one on the touchpad. That is why it needs Android 14.
- Keep the touchpad away from the Enter Bunker and Raid Again buttons, or the app can't see them. It tells you when you put it there.

✕ turns the cursor off too. Switching between Normal, Raid and presets doesn't.

## Times

| Setting | What it does | Default |
|---|---|---|
| Enter: wait before key | In LDPlayer the game ignored a key that came right when the button showed up, and then only the second press worked. If the log says `F 2x`, go higher. If it always says `F 1x`, try lower: that gets you in sooner. | 150 ms |
| Enter: press length | How long the key is pressed | 100 ms |
| Enter: press again after | Only when the button is still there after the key. A new bunker never waits for this. Too short can take you out again. | 600 ms |
| Tap: every / press length | Time from one tap to the next, and how long each presses | 200 / 80 ms |

## How it works

- `KeyService` runs in a process of its own that Shizuku starts, with the rights of `adb shell`. It makes a virtual USB keyboard with `/dev/uhid`, the way [scrcpy](https://github.com/Genymobile/scrcpy) does it. (Roblox ignores keys that don't come from a keyboard, like those of `adb shell input`.)
- The cursor is a virtual USB mouse made the same way. While a finger slides on the touchpad, an invisible window lies over the touchpad and catches the cursor. Otherwise Android would end the finger's touch when the cursor comes onto the touchpad.
- For Raid Again the same helper sends one tap, like `adb shell input tap`. Before that it checks that Roblox is in front.
- `Helper` is the app's side of it, `KeyEngine` decides which keys are down, `RaidEngine` goes through the steps of a raid, `CursorPad` is the touchpad. No key is pressed until Android lists the keyboard, plus 1 second for Roblox. The first keys of Walk and Hold are pressed once more a second later, in case they got lost.
- Enter looks at a spot of about 10 dp under E in a small copy of the screen (480 px), at every new picture. At least 60 % of the spot must be close to the picked color (red, green and blue each at most 40 away). After the key it waits until the color is gone: two pictures in a row and at least 0.1 s, not counting the first 0.2 s after the press. The screen is only copied while Enter or Raid is on, and no picture is saved or sent anywhere.

## Build

GitHub Actions builds the APK on every push (artifact **PZAautomationKeyboard-apk**), always signed with the same key.
