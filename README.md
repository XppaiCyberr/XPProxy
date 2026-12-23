# XPProxy

An Android app that runs a lightweight HTTP and SOCKS5 proxy directly on your phone so other devices can share its mobile data or VPN over hotspot, USB tethering, or the same Wi-Fi. No root required.

<p align="center">
  <img src="xpport.jpg" alt="XPProxy screenshot" width="320" />
</p>

## Why

Most Android proxy and tethering apps on the Play Store shove full-screen ads in your face every time you hit connect, lock basic options behind subscriptions, or ship closed-source blobs with trackers.

XPProxy exists to go against that. It is free and open source (FOSS), has zero ads, zero analytics, and zero third-party proxy SDKs. Just plain `java.net` sockets doing one job cleanly.

```
Client -> hotspot / USB / Wi-Fi -> Phone :8080 (HTTP) / :1080 (SOCKS5) -> mobile data / VPN
```

## Features

- **HTTP & SOCKS5 proxies** built on plain `java.net` sockets (HTTP `CONNECT` and plain HTTP forwarding, SOCKS5 RFC 1928 and RFC 1929 auth).
- **Security filters**: accepts connections only on client-facing LAN and tethering interfaces (`wlan`, `ap`, `swlan`, `rndis`, `ncm`, `usb`, `bt-pan`), blocks loopback and self-address destinations, and supports optional username/password authentication.
- **Foreground service stability**: partial wake lock, Wi-Fi lock, battery optimization exemption prompt, 10 s connect timeout, 5 min bidirectional idle timeout, and 256-connection cap.
- **Data usage monitoring**: persistent **Daily**, **Weekly (7d)**, and **Monthly (30d)** upload/download tracking.
- **Compact dark UI**: live reachable `IP:port` list with tap-to-copy, hotspot and network settings shortcuts, live connection and session counters, and the last 100 event logs.

## Client Setup

- **curl:**
  - HTTP: `curl -x http://PHONE_IP:8080 https://ifconfig.me`
  - SOCKS5: `curl -x socks5h://PHONE_IP:1080 https://ifconfig.me`
- **Windows:** Settings > Network & internet > Proxy > Manual setup (`PHONE_IP`, port `8080`).
- **Firefox:** SOCKS5 `PHONE_IP:1080` with **Proxy DNS when using SOCKS v5** enabled.
- **Whole PC:** Proxifier or sing-box in TUN mode (use one proxy port at a time and keep a Direct rule for `PHONE_IP`).

## Build

Requires JDK 17+ (or Android Studio JBR) and Android SDK Platform 37.0:

```bash
./gradlew testDebugUnitTest assembleDebug
./gradlew assembleRelease
```

For signed release builds, create a `keystore.properties` file in the repo root (gitignored):

```properties
storeFile=keystore/xpproxy-release.jks
storePassword=...
keyAlias=xpproxy
keyPassword=...
```
