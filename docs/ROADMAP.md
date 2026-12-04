# Roadmap — mterm-android

## A0 · Núcleo en Rust ✅

- [x] SSH con russh (`ring`, sin aws-lc: compila para Android sin cmake), clave o contraseña.
- [x] `known_hosts` propio con confianza en el primer uso; clave cambiada = bloqueo.
- [x] Clave ed25519 del dispositivo: generar, serializar, importar, línea pública; instalarla con contraseña.
- [x] Cliente del protocolo de mterm sobre `mterm proxy`: `ListSessions`, `ListAgents`, attach con réplica por pane.
- [x] Shell de respaldo para servidores sin mterm, emulado con `vt`.
- [x] `Snapshot` para pintar (colores ARGB del tema de mterm-gui, inverso, anchos).
- [x] `mterm-probe`: todo lo anterior desde el PC.

## A1 · APK mínima

- [x] Toolchain: SDK de `~/.cache/mmusic-dev` + NDK r30, `cargo-ndk`, targets `aarch64-linux-android` y `x86_64-linux-android` (`source scripts/android-env.sh`). El núcleo compila para arm64.
- [ ] `crates/jni`: `cdylib` con un runtime tokio; API por handles (conectar, listar, attach, input, resize, snapshot, sondeo de updates).
- [ ] App Compose: lista de servidores, alta (host, puerto, usuario), huella del servidor, sesiones del servidor.
- [ ] Vista de terminal: `Canvas` monoespaciado, cursor, teclado + fila de teclas extra, pegar.
- [ ] Claves: generación, Keystore; alta en servidores según ADR 0004 (copiar línea/comando, compartir, contraseña, vía otro servidor).

## A2 · Uso diario

- [ ] Reconexión automática (red, primer plano) con estado "reconectando" visible.
- [ ] Pestañas y panes: lista, gestos, cambiar de pane enfocado.
- [ ] Scroll del historial con el dedo (`Command::Scroll`), búsqueda, copiar texto.
- [ ] Paleta de comandos de mterm (nueva pestaña, lanzar agente…).
- [ ] Panel de agentes por servidor; notificación cuando uno te necesita (servicio en primer plano opcional).

## Cambios que pedirá a mterm

- [ ] Modo "un pane" por cliente: que el daemon dé al cliente móvil solo el pane enfocado a pantalla completa
      (sin tocar el zoom de los demás clientes).
- [ ] Canal de eventos de agentes para un cliente sin pantalla (hoy `Watch` es por sesión y `ListAgents` es una foto).
