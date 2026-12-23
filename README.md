# HAgraphs

An Android app that shows the history of your [Home Assistant](https://www.home-assistant.io/) sensors in home screen widgets.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/widget-light.png">
  <img src="docs/widget-dark.png" width="490" alt="A widget with a graph of the living room and outside temperature, and below it a graph of power usage">
</picture>

## Features

- Graph widgets: up to 4 numeric entities, over the last 1, 6 or 24 hours, or 3 or 7 days
- Small graph widgets: just the lines and the latest value, in a widget of 2×1. Make one larger to get the full graph, or a graph lower to get a small one
- Meter widgets: the latest value of one entity, on a scale that fits its values over the period you choose. Squarish widgets show an arc, wide and low ones a bar
- Entities with different units get separate panels on a shared time axis
- Live preview while you set up a widget
- Updates automatically, at an interval you choose per widget (15 minutes to 6 hours; meters also every 10 seconds, 1 minute or 5 minutes), or right away with the refresh button. Intervals under 15 minutes need the **Alarms & reminders** permission and pause while your phone sleeps
- Keeps showing the last graph when Home Assistant can't be reached
- Resizable, and follows dark mode

## Setup

You need Android 10 or later. There is no ready-made download yet, so [build the app](#building) first.

1. In Home Assistant, open your profile, go to **Security** and create a **long-lived access token**.
2. Open HAgraphs and enter the address of your server, such as `http://homeassistant.local:8123`, and the token.
3. On Android 17 and later, allow access to nearby devices. The app needs this to reach a server on your home network.
4. Tap **Add graph**, **Add small graph** or **Add meter**, then tap the new widget to choose what it shows.

To change a widget later, tap it.

## Good to know

- The app uses one server address. With a local address, widgets only update while your phone can reach your home network.
- Use `https://` if your server can be reached from the internet. With `http://`, the token is sent unencrypted.
- The token is stored encrypted on your phone. The app only talks to the server you enter.
- Home Assistant keeps 10 days of detailed history by default. If you keep less than 7 days, longer graphs will be incomplete.

## Building

Open the project in Android Studio and press **Run**, or use the command line:

```sh
./gradlew assembleDebug              # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest          # unit tests
./gradlew connectedDebugAndroidTest  # tests on a connected device or emulator
```

## License

[MIT](LICENSE)

HAgraphs is an independent project and is not affiliated with Home Assistant.
