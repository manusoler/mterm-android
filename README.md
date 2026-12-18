# mterm-android

App Android para usar desde el móvil las sesiones de [mterm](../mterm) de tus servidores.

- **Sesiones persistentes**: la app habla el protocolo de mterm por SSH (`mterm proxy`), igual que
  `mterm-gui --ssh`. Si el móvil se duerme, pierde cobertura o cambia de wifi a datos, la sesión
  sigue en el servidor y al volver se reconecta y aparece tal cual.
- **Agentes**: ver qué agentes de código (Claude Code, Codex…) están trabajando en cada servidor y
  recibir una notificación cuando uno te necesita.
- **Dictar por voz** lo que le quieres decir a un agente (o a la shell): lo repasas y se escribe
  en la terminal.
- **Subir ficheros** del móvil a la carpeta donde está la terminal (o a la que digas), por SSH, tanto
  en una sesión de mterm como en un shell normal.
- **Servidores sin mterm**: shell SSH normal, con la emulación VT de mterm en el móvil.
- **Sin terminal local**, a propósito.

Estado: hechas la app y las fases A0–A2 del [ROADMAP](docs/ROADMAP.md). Ver también [docs/DESIGN.md](docs/DESIGN.md).

## Compilar e instalar

```sh
source scripts/android-env.sh          # SDK, NDK y JDK (de ~/.cache/mmusic-dev)
cargo test --workspace                 # núcleo, puente y prueba de extremo a extremo por SSH
cd android
./gradlew assembleRelease              # compila el núcleo con cargo-ndk y la APK (solo arm64)
adb install -r app/build/outputs/apk/release/app-release.apk
```

La release solo lleva el núcleo para arm64 (los móviles); la de depuración, también x86_64 para el
emulador. Para probar la release en el emulador: `./gradlew assembleRelease -Pmterm.x86_64=true`.

La APK release va firmada con la clave de depuración: basta para instalarla en tu móvil, no para
publicarla.

## Primer uso

1. **Clave del móvil**: la app genera una clave ed25519 y la guarda cifrada con el Keystore.
2. **Añadir servidor** (host, puerto, usuario). Al conectar la primera vez, compara la huella con
   `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub` en el servidor y acéptala.
3. Si el servidor no acepta la clave, en «Clave del móvil» tienes la línea para `authorized_keys`,
   restringida por defecto (sin túneles ni reenvío de agente), o el comando que la instala. También
   puedes compartirla, instalarla con la contraseña o a través de otro servidor al que ya entres.
4. Para aprovechar el modo de un pane por pestaña y los avisos al momento, el servidor necesita un
   mterm con el ADR 0019 (`./install.sh` en el repo de mterm y `mterm upgrade`).
