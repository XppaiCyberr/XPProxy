# Proxy Tether: build plan

## Goal

An Android app that runs an HTTP and a SOCKS5 proxy on the phone, so other devices can use its mobile data or VPN over hotspot, USB tethering or the same Wi-Fi. No root.

```
Client ── hotspot / USB / Wi-Fi ──> Phone :8080 (HTTP) / :1080 (SOCKS5) ──> mobile data / VPN
```

Not in v1: switching tethering on from the app (normal apps can't), transparent proxying, UDP.

## Stack

- Kotlin, Jetpack Compose, coroutines, DataStore
- Plain `java.net` sockets, no proxy library
- minSdk 26, targetSdk 37

## Structure

```
app/src/main/java/<package>/
  MainActivity.kt
  ui/        MainScreen.kt, MainViewModel.kt, theme/
  service/   ProxyService.kt, Notifications.kt
  proxy/     ProxyServer.kt, HttpHandler.kt, SocksHandler.kt, Relay.kt, ClientFilter.kt
  net/       Interfaces.kt
  data/      SettingsStore.kt
```

## Manifest

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.CHANGE_NETWORK_STATE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.WAKE_LOCK" />
<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />
<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />

<service
    android:name=".service.ProxyService"
    android:foregroundServiceType="connectedDevice"
    android:exported="false" />
```

Ask at runtime for `POST_NOTIFICATIONS` (Android 13+) and `ACCESS_LOCAL_NETWORK` (Android 17+). Start the servers only after local network access is granted.

## Proxy behavior

### Listener
- Bind `0.0.0.0` on each enabled port.
- On accept, find the interface that holds `socket.localAddress`. Keep the connection only if the name starts with `wlan`, `ap`, `swlan`, `rndis`, `ncm`, `usb` or `bt-pan`. Names vary by device, so log rejected ones.
- Cap at 256 connections.

### HTTP
- Read the request head (max 32 KB) and keep any bytes read past it.
- `CONNECT host:port`: connect, reply `HTTP/1.1 200 Connection Established`, then relay.
- Plain requests: turn the full URL into a path, drop `Proxy-*` headers, set `Connection: close` (except upgrade requests), forward, then relay.
- Errors: 400 bad request, 407 auth required, 502 upstream failed.

### SOCKS5
- Follow RFC 1928, with username/password auth from RFC 1929.
- `CONNECT` only, with IPv4, IPv6 and domain addresses.
- Reply `0x07` to unsupported commands.

### Relay
- One blocking copy loop per direction, 32 KB buffers.
- Run on `Dispatchers.IO.limitedParallelism(512)`. The default IO dispatcher is limited to 64 threads, so about 32 connections would fill it.
- When one direction ends, call `shutdownOutput()` on the other side.
- Connect timeout 10 s. Close after 5 minutes with no data in either direction.
- On stop, close every socket. Cancelling a coroutine does not interrupt a blocking read.

## Security

- Apply the interface filter so mobile data and VPN interfaces are never served.
- Refuse destinations that resolve to loopback or to the phone's own addresses.
- Offer username/password, and use it on shared Wi-Fi. Never log the password.
- Chrome can't send SOCKS5 passwords, so use the HTTP port there when auth is on.

## UI (one screen)

- Start/stop button
- HTTP and SOCKS5 toggles with port fields (1024–65535)
- Reachable `IP:port` list with copy buttons, refreshed when networks change
- Active connections and data up/down
- Auth toggle, username, password
- Button to open network settings (`Settings.ACTION_WIRELESS_SETTINGS`)
- Last 100 log events

## Milestones

- [ ] **1. HTTP proxy** in a foreground service, with parser unit tests. Done when `curl -x http://PHONE_IP:8080 https://ifconfig.me` from a laptop shows the phone's public IP.
- [ ] **2. SOCKS5.** Done when `curl -x socks5h://PHONE_IP:1080 https://ifconfig.me` works.
- [ ] **3. UI**, IP list and notification with a Stop action.
- [ ] **4. Security**: interface filter, destination block, auth. Done when requests without credentials are refused and the proxy is unreachable over mobile data.
- [ ] **5. Stability**: wake lock, battery exemption, timeouts, stats. Done when a large download survives one hour with the screen off.
- [ ] **6. Later**: SOCKS5 UDP, PAC file, Quick Settings tile, QR code.

## Client setup

- **Windows:** Settings > Network & internet > Proxy > manual setup, then `PHONE_IP` and `8080`.
- **Firefox:** SOCKS5 `PHONE_IP:1080`, with "Proxy DNS when using SOCKS v5" ticked.
- **Whole PC:** Proxifier, or sing-box in TUN mode. UDP apps won't work in v1.

## Risks

| Problem | Fix |
|---|---|
| VPN app blocks LAN traffic | Enable "allow LAN" in the VPN app |
| Phone kills the service | Exempt the app from battery optimization |
| Phone IP changes after a hotspot restart | Refresh the IP list and update the client |
| Local network permission denied | Show a warning, since clients will only time out |
