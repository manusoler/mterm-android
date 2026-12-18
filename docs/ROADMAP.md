# Roadmap — mterm-android

## A0 · Núcleo en Rust ✅

- [x] SSH con russh (`ring`, sin aws-lc: compila para Android sin cmake), clave o contraseña.
- [x] `known_hosts` propio con confianza en el primer uso; clave cambiada = bloqueo.
- [x] Clave ed25519 del dispositivo: generar, serializar, importar, línea pública; instalarla con contraseña.
- [x] Cliente del protocolo de mterm sobre `mterm proxy`: `ListSessions`, `ListAgents`, attach con réplica por pane.
- [x] Shell de respaldo para servidores sin mterm, emulado con `vt`.
- [x] `Snapshot` para pintar (colores ARGB del tema de mterm-gui, inverso, anchos).
- [x] `mterm-probe`: todo lo anterior desde el PC.

## A1 · APK mínima ✅

- [x] Toolchain: SDK de `~/.cache/mmusic-dev` + NDK r30, `cargo-ndk`, targets `aarch64-linux-android` y `x86_64-linux-android` (`source scripts/android-env.sh`). El núcleo compila para arm64.
- [x] `crates/jni`: `cdylib` con un runtime tokio; API por handles (conectar, listar, attach, input, resize, snapshot, sondeo de updates). Los errores llegan como `MtermException` con tipo (`hostkey-unknown`, `hostkey-changed`, `auth`, `unsupported`, `error`).
- [x] App Compose: lista de servidores, alta (host, puerto, usuario), huella del servidor, sesiones del servidor.
- [x] Vista de terminal: `Canvas` monoespaciado, cursor, teclado + fila de teclas extra (Ctrl/Alt fijables), pegar.
- [x] Claves: generación, Keystore; alta en servidores según ADR 0004 (copiar línea/comando, compartir, contraseña, vía otro servidor).
- [x] Prueba de extremo a extremo en `cargo test` (`crates/core/tests/e2e.rs`): servidor russh dentro del test, con daemon de mentira y shell con eco.
- [x] Probado en el emulador (AVD propio `mterm-api35`, x86_64): claves, alta de servidor, huella real contra el sshd del PC (coincide con `ssh-keyscan`), pantalla de clave rechazada, vista previa de la terminal. APK release (R8): 10 MB; la de depuración, 30 MB.
- [x] Probado contra un servidor de verdad (04-12-2026: emulador → sshd y daemon de mterm del PC): sesiones y agentes reales, sesión nueva, teclado (16×36 con el teclado en pantalla), pane único con un split hecho desde el PC y flechas para cambiar de pane, y aviso de un agente que llega al momento por `WatchAgents`.

## A2 · Uso diario ✅

- [x] Reconexión automática (red, primer plano, espera creciente hasta 30 s) con estado "reconectando" visible.
- [x] Pestañas y panes: chips de pestañas (mantener pulsado: renombrar) y de panes; con `single-pane`, flechas por dirección.
- [x] Scroll del historial con el dedo (`Command::Scroll`), pellizco para el tamaño de letra, búsqueda, copiar texto.
- [x] Paleta de comandos de mterm (nueva pestaña, split, lanzar agente…).
- [x] Panel de agentes por servidor; notificación cuando uno te necesita (servicio en primer plano opcional, por servidor). No avisa del pane que ya tienes delante.
- [x] Dictar por voz («Dictar»): se repasa lo dictado y se escribe en el pane, con o sin Intro. Probado en un móvil de verdad (18-12-2026): lo dictado llega a Claude Code y «Enviar» lo envía solo.

## A3 · Ficheros

- [x] Subir un fichero del móvil al servidor («⋮» → Subir fichero…): selector del sistema, carpeta de destino editable (la del pane, si se sabe) y progreso. Por un canal SSH propio con `cat` (ni SFTP ni protocolo de mterm): vale igual en una sesión de mterm que en un shell SSH. Al acabar ofrece pegar la ruta en la terminal.
- [x] Probado en el emulador (15-12-2026, API 35) contra un sshd y un daemon de mterm aparte: sesión de mterm (carpeta dicha por el daemon), shell SSH (con y sin OSC 7), fichero que ya existe, carpeta que no existe.
- [ ] Fuera a propósito: descargar, subir carpetas y explorador de ficheros remoto.

## Cambios en mterm (ADR 0019 de mterm) ✅

Sin cambiar `PROTOCOL_VERSION`: variantes nuevas al final y pregunta de capacidades (`Features`).
Con un daemon anterior la app funciona igual que antes: splits repartidos y avisos por sondeo.

- [x] Modo "un pane" por cliente (`SinglePane`): mientras el móvil manda en el tamaño, cada pestaña
      enseña solo su pane enfocado a pantalla completa; el PC recupera sus splits al volver a mandar.
- [x] Canal de eventos de agentes (`WatchAgents`): la lista al conectar y en cada cambio. El servicio
      de avisos lo usa en vez de sondear `ListAgents`.
- [x] mterm nuevo instalado en el PC (`./install.sh`, `mterm upgrade` en caliente). En los demás servidores, lo mismo cuando toque.
- [x] Directorio del pane enfocado (`PaneCwd`, capacidad `pane-cwd`): para proponer dónde dejar un fichero que se sube. Con un daemon anterior se propone el del agente del pane, lo que el shell anuncie por OSC 7 o `~`.
