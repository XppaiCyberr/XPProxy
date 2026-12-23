# XPProxy

An Android app that runs a lightweight HTTP and SOCKS5 proxy directly on your phone so other devices can share its mobile data or VPN over hotspot, USB tethering, or the same Wi-Fi — no root required.

```
Client ── hotspot / USB / Wi-Fi ──> Phone :8080 (HTTP) / :1080 (SOCKS5) ──> mobile data / VPN
```

## Features

- **HTTP & SOCKS5 proxies** built on plain `java.net` sockets (HTTP `CONNECT` + plain HTTP forwarding, SOCKS5 RFC 1928 + RFC 1929 auth).
- **Security filters**: binds to client-facing LAN/tether interfaces only (`wlan`, `ap`, `swlan`, `rndis`, `ncm`, `usb`, `bt-pan`), blocks loopback and self-address destinations, and supports optional username/password authentication.
- **Foreground service stability**: partial wake lock, Wi-Fi lock, battery optimization exemption prompt, 10 s connect timeout, 5 min bidirectional idle timeout, and 256-connection cap.
- **Data usage monitoring**: persistent **Daily**, **Weekly (7d)**, and **Monthly (30d)** upload/download tracking.
- **Compact dark UI**: live reachable `IP:port` list with tap-to-copy, hotspot/network settings shortcuts, live connection & traffic stats, and last 100 event logs.

## Client Setup

- **curl:**
  - HTTP: `curl -x http://PHONE_IP:8080 https://ifconfig.me`
  - SOCKS5: `curl -x socks5h://PHONE_IP:1080 https://ifconfig.me`
- **Windows:** Settings → Network & internet → Proxy → Manual setup (`PHONE_IP`, port `8080`).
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
