# Discrete Build

The discrete version of *AndBible* is meant to be used in environments where Bible
applications are not tolerated. It appears as a calculator application.

## Usage

Discrete mode is a separate app on Android and a setting on iPhone, iPad and Mac. It is not available on Windows and Linux; see [Platform differences](platform_differences.md).

With the discrete version, the user first sees a calculator application where
it is possible to do basic calculations. To enter *AndBible*, type the secret PIN
code and press `=`.

The default PIN is **1234**.

Once the app is set up, the PIN can be changed in
`Application Preferences > Calculator PIN`.

## Android speech and activity status

Starting Speak in discrete mode does not ask for notification permission. Speech
can continue in the background without this permission, but Android 13 and later
hide its notification when permission has not been granted.

**Show background activity in the menu** is on by default (as in the standard build).
In the discrete build, use the main menu to check ongoing activity while notifications are hidden. You
can turn this preference off in Application Preferences. Leaving the app still
locks it behind the calculator as usual.

If notifications are visible, tapping a download, installation, search-indexing or
AI activity notification brings the app back like tapping its launcher icon.
Returning from the background (for example from the home screen) or starting after
Android has killed the app asks for the calculator PIN. Returning from another app
opened by AndBible, such as a browser, share sheet or system file picker, also asks
for the PIN, even when a file selection returns normally. This fail-safe rule protects
content if you visit the home screen while the other app is open. Navigation within
AndBible and screen rotation do not require another PIN. An already open, unlocked
app stays on its current screen; notification taps do not close editors or interrupt
file pickers and ongoing work.
In calculator mode these notifications return to the current screen (or the reading
screen on a fresh start), rather than opening the separate progress screen.
The same PIN protection applies when the calculator is enabled in the standard
Android build, including notifications posted before it was enabled.

While the calculator is on, a headset button does not start speech when the app is not
running; it works as usual while the app runs, also when only a widget has started it. **Play** in the speech
notification still starts speech. Error notifications have no **Report** button then.

With the calculator on in the standard Android build, sharing a module file to the
app or opening one with it asks for the PIN first. Nothing is installed without it.

The discrete build does not accept module files shared or opened from other apps.
To install a module file, unlock the app and use its internal installation command.

## iOS

On iOS, discrete mode uses a calculator icon for the app. iOS shows a system
confirmation when the icon changes; this confirmation cannot be hidden. Turning
discrete mode off restores the primary icon. The app name remains AndBible: the
calculator gate hides content before PIN unlock, but does not hide the app's
identity from iOS or from someone inspecting the device.

While discrete mode is on, new spoken-passage updates show the localized
calculator title on system media controls, without the book, passage or artwork.
Changing the mode during speech takes effect on the next passage update.
Notification permission requests are skipped in discrete mode because the system
prompt names the app. In-app error dialogs still show their messages; they are
not system notifications.

## Download

The discrete build is available from the
[GitHub releases page](https://github.com/AndBible/and-bible/releases/latest).
<!-- if beta -->
The discrete build of the AndBible 6.0 beta is in the newest *Beta release* on the
[GitHub releases page]({{ beta_release }}).
<!-- end -->

Click the “Assets” drop-down and download the file named
`calculator-production-###.apk` (where `###` is the version number).
