# Diseño — mterm-android

> Documento vivo. Las decisiones y su porqué, en [`adr/`](adr/). El plan, en [`ROADMAP.md`](ROADMAP.md).

## Visión

El móvil como **otro cliente más** de los daemons de mterm de tus servidores: no un emulador de
terminal con SSH (ya hay muchos), sino una ventana a sesiones que viven en el servidor y a los
agentes que corren en ellas. Lo que se hace en el móvil se ve en el PC y al revés.

No abre terminales locales (ADR 0001).

## Arquitectura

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

- **Núcleo en Rust** (`crates/core`) reutiliza tal cual los crates `protocol` (mensajes, `Replica`)
  y `vt` (emulación) de mterm. Es testeable en el PC y se prueba contra servidores reales con
  `mterm-probe` sin pasar por Android.
- **SSH propio** con `russh` (ADR 0002): en Android no hay binario `ssh`. Una conexión por servidor;
  cada sesión conectada, consulta (`ListSessions`, `ListAgents`) o shell va por su propio canal.
- **Dos modos por servidor**, detectados al conectar (`mterm --version`):
  1. *mterm*: cliente del protocolo; el daemon tiene el grid y manda diffs (ADR 0002 de mterm).
  2. *shell*: pty SSH normal; el móvil emula con `vt`. No sobrevive a desconexiones.
- **Interfaz en Kotlin + Compose** (ADR 0003). La terminal se pinta en un `Canvas` a partir de una
  `Snapshot`: arrays planos de caracteres, colores ARGB ya resueltos y atributos. Pocos cruces JNI
  y grandes, no un objeto por celda.

## Comportamientos de móvil

- **Reconexión transparente**: keepalive SSH cada 15 s; al volver a primer plano o cambiar de red se
  reconecta y se vuelve a hacer attach (el daemon manda un frame completo). Es lo que da mosh, pero
  gratis, porque el estado vive en el daemon.
- **Tamaño**: en mterm manda el último cliente activo (ADR 0009 de mterm). Si escribes desde el móvil
  la sesión pasa a su tamaño y el PC recorta; al volver al PC, recupera el suyo. La app manda
  `Deactivate` al irse a segundo plano y `Activate` al volver.
- **Una cosa a la vez**: en un móvil no caben splits. Al conectar, la app pregunta las capacidades
  del daemon (`Features`, ADR 0019 de mterm). Si tiene `single-pane`, pide `SinglePane(true)`:
  mientras el móvil manda en el tamaño, cada pestaña enseña solo el pane enfocado a pantalla completa.
  En ese modo se cambia de pane con flechas por dirección. Con un daemon anterior, los panes se
  reparten la pantalla y se elige uno con chips numerados.
- **Teclado**: IME de Android + fila de teclas extra (Esc, Tab, Ctrl, Alt, flechas, `|`, `~`, `/`)
  y atajos de mterm (prefijo `Ctrl+a`) en una paleta táctil.
- **Dictado**: «Dictar» (fila de teclas extra y «⋮») abre un cuadro de texto normal que escucha con
  el `SpeechRecognizer` del móvil (permiso de micrófono, pedido la primera vez) o con el micrófono
  del teclado. Lo dictado se repasa y se escribe en el pane como pegado (en una línea si el programa
  no pidió corchetes) y, con «Enviar», un Intro 150 ms después: Claude Code toma un Intro pegado al
  texto como parte de lo pegado. En la propia terminal no hay dictado: el teclado va como contraseña
  visible y sin aprender, y así Gboard no ofrece su micrófono.
- **Avisos de agentes**: un servicio en primer plano opcional, activable por servidor, lanza una
  notificación cuando un agente pasa a `NeedsInput` o termina con error. Tocarla abre la sesión con ese
  pane enfocado. Con `watch-agents`, el servicio tiene un canal `WatchAgents` abierto y el daemon le
  manda cada cambio. Con un daemon anterior, el servicio pregunta `ListAgents` cada *n* segundos (ajustable).

- **Subir ficheros**: el fichero se elige con el selector del sistema (sin permisos de
  almacenamiento) y viaja por un canal SSH propio de la conexión del servidor: `cat` a un `.part`
  junto al destino y, al acabar, comprobación de tamaño y `mv` (un corte no deja un fichero a
  medias con el nombre bueno). No pasa por el daemon ni por la terminal, así que funciona igual
  con mterm que con un shell SSH. El destino se propone, no se impone: la carpeta del pane (se
  la pregunta al daemon, `pane-cwd`; si no, la del agente o la que el shell anuncie por OSC 7) o
  `~`, y se puede cambiar. Mientras dura, desde que se abre el selector, hay un servicio en
  primer plano: Android 15 corta las conexiones de una app a los ~5 s de dejar de verse, y eso
  mataría el shell SSH desde el que se sube.

## Seguridad

- Clave ed25519 generada en el dispositivo; la privada, cifrada con una clave del Android Keystore.
  Se puede importar una existente (formato OpenSSH, con frase).
- `known_hosts` propio con confianza en el primer uso: un servidor nuevo enseña su huella SHA-256 y hay
  que aceptarla; una clave cambiada se bloquea sin opción de "aceptar y seguir".
- La contraseña solo para el primer contacto: la app instala su clave pública en `authorized_keys` y
  a partir de ahí entra con clave. No se guardan contraseñas.
- Sin puertos ni servicios propios: todo va por SSH (ADR 0008 de mterm).
