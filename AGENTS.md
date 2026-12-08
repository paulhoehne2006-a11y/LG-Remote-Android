# LG-Remote-Android

Fernbedienung für LG OLED (webOS) über Modern-LG-Hub (HTTP :8080) und SSAP-WebSocket (wss :3001 / ws :3000). Kotlin 2.0, Compose, OkHttp, kein DI, SharedPreferences. Modul `:app`.

## Befehle
- Build und Tests: `./gradlew testDebugUnitTest assembleDebug -q`
- Lint: `./gradlew lintDebug`

## Fallen
- TrustAll-TrustManager nur für die TV-Verbindung in `data/WebOsPointerClient.kt`; nie auf andere Hosts ausweiten.
- Cleartext ist für den Hub nötig (`res/xml/network_security_config.xml`); keine weiteren Hosts freigeben.
- Push auf `main` erzeugt per CI das GitHub-Release `latest`.
- TV-Funktionen sind ohne Gerät ungeprüft.
