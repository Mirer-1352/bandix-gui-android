# Bandix Android

English | [简体中文](README.zh.md)

<img src="assets/icons/bandix-128.png" width="96" height="96" alt="Bandix icon">

A native Android client for [Bandix](https://github.com/timsaya/bandix). Connect to the Bandix service on your router to monitor LAN and WAN traffic and manage per-device policies.

## Install

Download the `bandix-android-*.apk` asset from [GitHub Releases](https://github.com/Mirer-1352/bandix-gui-android/releases/latest). The app requires Android 8.0 or later and access to a running Bandix service.

The official APK uses its own release signature. If you installed a development APK with the same package name, note your server address before uninstalling it. Uninstalling clears local preferences and cached history.

## Connect

1. Connect your phone or tablet to a network that can reach the router.
2. In the router's Bandix settings, set the service to listen on its LAN address.
3. Open **Menu → Settings**, enter the address (for example, `http://192.168.1.1:8686`), and select **Verify and save**.

## What you can do

- **Live traffic** updates once a second and charts up to one hour of LAN or WAN traffic, depending on the server's retention. Sort devices by IP address, current speed, or usage. Expand each device's history while keeping other charts open.
- **Timeline** shows hourly or daily upload or download for a selected date range and set of devices. Bars scale with traffic volume, and the grid adjusts to the plotted range and screen width. The device picker sorts by total usage for the selected range.
- **Policies** include global WAN limits, exemptions, scheduled device limits, and per-device quotas. Support for separate upload and download quotas depends on the server version.

Bandix on the router collects traffic, stores the source history, and enforces policies. The Android app caches previously queried time ranges on the device.

## Source and build

The Android project is in [`android/`](android/). See the [build guide](android/README.md#构建) for the debug and release builds. This project is based on the [upstream Bandix GUI desktop client](https://github.com/timsaya/bandix-gui).
