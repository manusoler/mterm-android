<h1 align="center">mterm-android</h1>

<p align="center">
  <b>Las sesiones de mterm de tus servidores, en el móvil.</b><br>
  Sales de casa, el agente sigue trabajando en el servidor, y cuando te necesita te avisa el teléfono.
</p>

<p align="center">
  <img alt="Versión 0.1.1" src="https://img.shields.io/badge/versi%C3%B3n-0.1.1-blue">
  <img alt="Android 8.0 o posterior" src="https://img.shields.io/badge/Android-8.0%2B-3ddc84">
  <img alt="Solo arm64" src="https://img.shields.io/badge/ABI-arm64--v8a-lightgrey">
  <img alt="Núcleo en Rust, interfaz en Kotlin y Compose" src="https://img.shields.io/badge/Rust%20%2B%20Kotlin-Compose-orange">
</p>

<p align="center">
  <a href="../../releases/latest"><b>Descargar la APK</b></a> ·
  <a href="#cómo-se-usa">Cómo se usa</a> ·
  <a href="#primer-uso">Primer uso</a> ·
  <a href="#para-desarrolladores">Compilar</a>
</p>

---

App Android para usar desde el móvil las sesiones de **mterm** (el proyecto hermano de
escritorio) de tus servidores. No es otro emulador de terminal con SSH: es una ventana a
sesiones que viven en el servidor y a los agentes de código que corren en ellas. Lo que haces
en el móvil se ve en el PC y al revés.

Si el servidor no tiene mterm, la app abre un shell SSH normal.

## Características

- **Sesiones persistentes.** La app habla el protocolo de mterm por SSH (`mterm proxy`), igual
  que `mterm-gui --ssh`. Si el móvil se duerme, pierde cobertura o cambia de wifi a datos, la
  sesión sigue en el servidor y al volver se reconecta y aparece tal cual.
- **Agentes.** Ves qué agentes de código (Claude Code, Codex…) están trabajando en cada
  servidor y recibes una notificación cuando uno te necesita o termina con error. Tocarla abre
  la sesión con ese pane delante. No avisa del pane que ya estás mirando.
- **Dictar por voz** lo que le quieres decir a un agente (o a la shell): lo repasas y se
  escribe en la terminal, con o sin Intro.
- **Subir ficheros** del móvil a la carpeta donde está la terminal (o a la que digas), por SSH,
  tanto en una sesión de mterm como en un shell normal. Al acabar ofrece pegar la ruta en la
  terminal.
- **Pestañas y panes de mterm** adaptados al móvil: un pane a pantalla completa por pestaña, y
  flechas para pasar al de al lado. Los splits del PC siguen ahí cuando vuelves a él.
- **Paleta de comandos** táctil: nueva pestaña, dividir, zoom, lanzar un agente, buscar en el
  historial…
- **Servidores sin mterm**: shell SSH normal, con la emulación VT de mterm en el móvil. Ese
  shell no sobrevive a una desconexión.
- **Sin terminal local**, a propósito ([ADR 0001](docs/adr/0001-sin-terminal-local.md)).
- **Sin servicios intermedios**: todo va por SSH, del móvil a tu servidor.

## Cómo se usa

### Pantallas

1. **Servidores**: la lista, con «+» para añadir uno. Arriba, la llave («Clave del móvil») y
   los ajustes. Un servidor vigilado enseña «⚠ N» si hay agentes esperándote.
2. **Ficha del servidor**: la versión de mterm que tiene, sus agentes y sus sesiones. Desde
   aquí, «Nueva sesión» o «Shell SSH».
3. **Terminal**: arriba, las pestañas y el botón de panes; abajo, la fila de teclas extra
   sobre el teclado.

### Gestos en la terminal

| Gesto | Qué hace |
| --- | --- |
| Tocar | Abre el teclado |
| Arrastrar arriba o abajo | Recorre el historial, con inercia. Si el programa pide el ratón (Claude Code a pantalla completa, htop…) manda la rueda; en pantalla alternativa (less, vim…), flechas |
| Pellizcar | Cambia el tamaño de letra (de 7 a 28 sp) |
| Mantener pulsado | Menú «Texto»: pegar, copiar toda la pantalla o seleccionar texto |
| Mantener pulsada una pestaña | Renombrarla |
| Tocar «↓ Abajo» | Vuelve al final del historial (también al escribir) |

Al copiar se unen las líneas que un agente (Claude Code…) partió para que cupieran en la
pantalla: un comando largo se copia en una sola línea. En «Seleccionar texto…», el interruptor
«Unir líneas partidas» enseña la pantalla tal cual.

### Fila de teclas extra

Va encima del teclado y se desplaza de lado:

- **⋮** abre la paleta de comandos; **⚠ N** salta al agente que te necesita.
- **Dictar**, al principio para tenerlo a mano.
- **Esc**, **Ctrl**, **Alt**, **Tab** y las cuatro flechas. Ctrl y Alt valen para la próxima
  tecla con un toque, y quedan fijos si los mantienes pulsados.
- Símbolos incómodos en un teclado de móvil: `|` `~` `/` `-` `_` `*` `&` `;` `$` `'` `"`
  `` ` `` `<` `>` `{` `}` `[` `]`.
- **Inicio**, **Fin**, **RePág**, **AvPág**, **Supr**, **Pegar** y **F1**–**F12**.

Con un teclado físico funcionan Ctrl, Alt, las flechas, Inicio/Fin, RePág/AvPág, Insert, Supr,
Esc, Tab y F1–F12.

### Paleta de comandos («⋮»)

| Grupo | Comandos |
| --- | --- |
| Texto | Pegar · Dictar… · Copiar toda la pantalla · Seleccionar texto… · Letra más grande / más pequeña |
| Ficheros | Subir fichero… |
| Agentes | Agente que te necesita · Lanzar agente… (perfil y petición, por ejemplo `claude arregla los tests`; con `--worktree=nombre`, en un worktree aparte) |
| Pestañas | Nueva · Siguiente · Anterior · Renombrar… · Cerrar |
| Panes | Dividir a la derecha · Dividir hacia abajo · Zoom · Mover a una pestaña nueva · Cerrar |
| Historial | Buscar… · Buscar siguiente · Ir abajo |

Los de agentes, pestañas, panes y búsqueda necesitan mterm en el servidor; en un shell SSH
quedan los de texto, ficheros e «Ir abajo».

### Dictar

«Dictar» abre un cuadro de texto normal que escucha con el reconocimiento de voz del móvil (o
con el micrófono del teclado). Repasas lo dictado y lo escribes en el pane; con «Enviar», se
manda además un Intro. En la propia terminal el teclado no ofrece su micrófono: por eso el
botón.

### Subir un fichero

«⋮» → «Subir fichero…». Eliges el fichero con el selector del sistema y la carpeta de destino,
que la app propone (la del pane, si se sabe; si no, `~`) y puedes cambiar. Viaja por un canal
SSH propio: se escribe en un `.part` y solo al acabar, tras comprobar el tamaño, toma su
nombre, así que un corte no deja un fichero a medias. Descargar, subir carpetas y un explorador
de ficheros remoto quedan fuera a propósito.

### Avisos de agentes

Se activan por servidor («Avisar de los agentes», al editarlo) y requieren mterm en él. Un
servicio en primer plano mantiene la conexión SSH y lanza la notificación cuando un agente te
necesita. Con el móvil bloqueado el aviso solo dice «Un agente te necesita» y el servidor; el
detalle se enseña si lo activas en los ajustes.

### Ajustes

- Tamaño de letra de la terminal, con vista previa.
- Cada cuántos segundos consultar los agentes (para servidores cuyo mterm no sabe avisar solo).
- Detalle de los avisos en la pantalla de bloqueo.
- Bloqueo opcional con huella o con el bloqueo del móvil, al abrir la app y al volver tras 5
  minutos fuera. Apagado por defecto.
- Portapapeles desde el servidor: cuando un programa (vim, tmux…) quiere copiar algo en el
  portapapeles del móvil, preguntar cada vez, copiar sin preguntar o no dejar nunca.

## Instalación

Descarga la APK de la [última versión publicada](../../releases/latest) e instálala en el
móvil, o con `adb`:

```sh
adb install -r mterm-android.apk
```

> Las versiones publicadas van firmadas con la clave del proyecto. Si tenías instalada una APK
> compilada a mano (firmada con la clave de depuración), desinstálala antes: Android no admite
> como actualización una APK firmada con otra clave.

### Requisitos

- **Android 8.0 (API 26) o posterior**, en un móvil **arm64**. La release solo lleva el núcleo
  para arm64.
- Un servidor al que llegues por **SSH**. Con **mterm** instalado en él tienes sesiones
  persistentes, agentes y avisos; sin él, un shell SSH normal.
- Para aprovechar el modo de un pane por pestaña y los avisos al momento, el servidor necesita
  un mterm con el ADR 0019 (`./install.sh` en el repo de mterm y `mterm upgrade`). Con uno
  anterior la app funciona igual, con los panes repartidos en la pantalla y avisos por sondeo.

### Permisos

| Permiso | Para qué |
| --- | --- |
| Internet y estado de la red | Conectar por SSH con tus servidores y reconectar al cambiar de red |
| Notificaciones | Los avisos de agentes |
| Servicio en primer plano | Mantener la conexión mientras se vigilan los agentes o se sube un fichero |
| Micrófono | Solo para «Dictar», mientras ese diálogo está abierto. Se pide la primera vez |
| Biometría | El bloqueo opcional de la app |

No pide permisos de almacenamiento: los ficheros se eligen con el selector del sistema. La
copia de seguridad de Android está desactivada para la app.

## Primer uso

1. **Clave del móvil**: la app genera una clave ed25519 y la guarda cifrada con el Keystore.
2. **Añadir servidor** (host, puerto, usuario; también vale escribir `usuario@host:puerto`). Al
   conectar la primera vez, compara la huella con
   `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub` en el servidor y acéptala.
3. Si el servidor no acepta la clave, en «Clave del móvil» tienes la línea para
   `authorized_keys`, restringida por defecto (sin túneles ni reenvío de agente), o el comando
   que la instala. También puedes compartirla, instalarla con la contraseña o a través de otro
   servidor al que ya entres.
4. Abre una sesión con «Nueva sesión», o entra en una que ya exista: es la misma que ves desde
   el PC.

## Seguridad

- La clave privada se genera en el dispositivo y se guarda cifrada con una clave del Android
  Keystore. Se puede importar una existente (formato OpenSSH, con frase), aunque es mejor una
  propia del móvil: así puedes quitarle el acceso solo a él.
- `known_hosts` propio con confianza en el primer uso: un servidor nuevo enseña su huella
  SHA-256 y hay que aceptarla; una clave cambiada se bloquea, sin opción de «aceptar y seguir».
- La contraseña, solo para el primer contacto: sirve para instalar la clave pública en
  `authorized_keys` y no se guarda.
- La línea de `authorized_keys` va por defecto sin reenvío de puertos ni de agente. Si pierdes
  el móvil, quita su línea en cada servidor.
- No se aceptan claves de host `ssh-rsa` con SHA-1.
- Lo que un programa del servidor quiere copiar al portapapeles se pregunta antes, con una
  muestra. Al pegar varias líneas en un programa que no distingue lo pegado, también.
- Con una terminal a la vista, la pantalla de Recientes no guarda su miniatura (Android 13+).
- Sin puertos ni servicios propios: todo va por SSH.

## Estado

Versión 0.1.1. Hechas la app y las fases A0–A2 del [ROADMAP](docs/ROADMAP.md), además de la
subida de ficheros (A3). El diseño está en [docs/DESIGN.md](docs/DESIGN.md) y las decisiones,
en [docs/adr/](docs/adr/).

## Para desarrolladores

### Arquitectura

```
┌──────────────────────── APK ────────────────────────┐            ┌──── servidor ────┐
│ Kotlin + Jetpack Compose                            │            │                  │
│   servidores · sesiones · agentes · terminal        │            │                  │
│   (Canvas) · teclado + fila de teclas extra         │            │                  │
│        │ JNI (arrays planos)                        │            │                  │
│ libmterm_mobile.so (Rust)                           │   SSH      │                  │
│   ssh (russh) ── canal "mterm proxy" ───────────────┼──────────► │ mterm proxy ─►   │
│        │         canal shell (respaldo) ────────────┼──────────► │ mtermd (sesiones,│
│   daemon: protocol + Replica por pane               │            │ agentes)  / sh   │
│   shell:  vt::Terminal local                        │            │                  │
│   screen: Snapshot (celdas, ARGB, atributos)        │            │                  │
└─────────────────────────────────────────────────────┘            └──────────────────┘
```

El núcleo en Rust reutiliza los crates `protocol` y `vt` de mterm, trae su propio SSH (`russh`:
en Android no hay binario `ssh`) y se prueba en el PC sin pasar por Android. La interfaz pinta
la terminal en un `Canvas` a partir de una foto de la pantalla. Más detalle en
[docs/DESIGN.md](docs/DESIGN.md).

### Requisitos

- El repositorio hermano **mterm** clonado al lado (`../mterm`): los crates `protocol` y `vt`
  se usan por ruta.
- Rust con los targets `aarch64-linux-android` y `x86_64-linux-android`, y `cargo-ndk`.
- SDK de Android (API 35), NDK y JDK 21. `scripts/android-env.sh` los busca en
  `~/.cache/mmusic-dev`; para usar otro SDK, define `ANDROID_HOME` (y `JAVA_HOME`) antes de
  cargarlo.

### Compilar e instalar

```sh
source scripts/android-env.sh          # SDK, NDK y JDK (de ~/.cache/mmusic-dev)
cargo test --workspace                 # núcleo, puente y prueba de extremo a extremo por SSH
cd android
./gradlew assembleRelease              # compila el núcleo con cargo-ndk y la APK (solo arm64)
adb install -r app/build/outputs/apk/release/app-release.apk
```

La release solo lleva el núcleo para arm64 (los móviles); la de depuración, también x86_64
para el emulador. Para probar la release en el emulador:
`./gradlew assembleRelease -Pmterm.x86_64=true`.

Sin más ajustes, la release se firma con la clave de depuración del equipo, que basta para
instalarla en tu móvil.

### Publicar una versión

`scripts/publicar.sh` publica desde tu equipo: ejecuta las pruebas (`cargo test --workspace` y
las unitarias de la app), compila la release, la firma con la clave del proyecto y crea la
versión en la forja con la APK (`mterm-android.apk`) y la lista de cambios, que sale de los
mensajes de commit desde la etiqueta anterior.

```sh
scripts/publicar.sh clave     # una sola vez: crea la clave de firma en .firma/ y anota su huella
scripts/publicar.sh ensayo    # prueba, compila y firma, sin etiquetar ni publicar
scripts/publicar.sh v0.2.0    # etiqueta, sube y publica la versión 0.2.0
```

- La clave vive en `.firma/`, que git ignora. **Guarda una copia en un sitio seguro y no la
  subas a ningún sitio**: sin ella no se pueden publicar actualizaciones de las instalaciones
  existentes. Su huella pública está en `scripts/firma.sha256`, y el script se niega a publicar
  una APK firmada con otra clave.
- Antes de publicar, sube `versionCode` y `versionName` en `android/app/build.gradle.kts` y haz
  commit: la etiqueta debe coincidir con `versionName`.
- Hace falta un token de la forja con permiso de escritura sobre el repositorio, en la variable
  `FORJA_TOKEN` o en el fichero `~/.config/publicar/forja-token`.
- Con `ESPEJO_GITHUB_REPO` (`usuario/repositorio`) y `ESPEJO_GITHUB_TOKEN`, la misma versión se
  repite en GitHub.

### Otros comandos

```sh
cargo build                 # compilación de desarrollo (PC)
cargo clippy --workspace    # no añadas avisos nuevos
cargo run -p mterm-probe -- usuario@host info   # probar el núcleo contra un servidor real
source scripts/android-env.sh && cargo ndk -t arm64-v8a build --release   # solo el núcleo, para Android
```

`mterm-probe` es el núcleo desde el PC:
`mterm-probe [-p PUERTO] [-k CLAVE] [--accept HUELLA] usuario@host (info | attach [SESIÓN] | shell | put FICHERO [CARPETA])`.

### Pruebas

- `cargo test --workspace`: núcleo y puente, con una prueba de extremo a extremo
  (`crates/core/tests/e2e.rs`) que levanta un servidor SSH dentro del test, con un daemon de
  mentira y un shell con eco.
- `android/app/src/test/`: pruebas unitarias de la app (codificación de teclas, direcciones,
  errores de conexión, huellas, subidas).

### Estructura

| Ruta | Qué hay |
| --- | --- |
| `crates/core` | Núcleo sin interfaz: SSH con russh, cliente del protocolo de mterm, shell de respaldo con `vt`, snapshots para pintar, claves |
| `crates/jni` | Puente JNI (`libmterm_mobile.so`): API por handles sobre un runtime tokio |
| `bins/probe` | `mterm-probe`, el núcleo desde el PC |
| `android/` | La app: Kotlin + Jetpack Compose (`es.mterm.android`) |
| `scripts/android-env.sh` | Entorno para compilar para Android |
| `scripts/publicar.sh`, `scripts/firma.sha256` | Publicación de versiones y huella pública de la clave de firma |
| `docs/` | [Diseño](docs/DESIGN.md), [plan](docs/ROADMAP.md) y [decisiones](docs/adr/) |

Quien vaya a tocar el código, que lea antes [AGENTS.md](AGENTS.md) y
[docs/DESIGN.md](docs/DESIGN.md).

## Licencia

mterm-android se distribuye bajo la licencia **MIT**: consulta [LICENSE](LICENSE).
