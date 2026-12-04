# 0003 — Interfaz en Kotlin + Compose; la terminal, en un Canvas

**Estado:** aceptada · 2026-12-04

**Contexto.** mterm-gui es winit + OpenGL + egui. Todo eso existe para Android, pero el teclado en
pantalla (IME), la accesibilidad, las notificaciones y los servicios en primer plano son de primera
clase solo en el toolkit nativo.

**Decisión.** Interfaz nativa (Kotlin + Jetpack Compose). El núcleo en Rust entrega `Snapshot`s
(arrays planos) por JNI y la terminal se pinta en un `Canvas` con fuente monoespaciada. Si el
rendimiento no llegara, se cambia esa vista por un `SurfaceView` con OpenGL ES sin tocar el resto.

**Descartadas.** Reutilizar mterm-gui entero en Android (IME y gestos con egui/winit son frágiles, y
su chrome es de escritorio). Flutter/React Native: una capa más sin ventaja.
