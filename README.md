# mterm-android

App Android para usar desde el móvil las sesiones de [mterm](../mterm) de tus servidores.

- **Sesiones persistentes**: la app habla el protocolo de mterm por SSH (`mterm proxy`), igual que
  `mterm-gui --ssh`. Si el móvil se duerme, pierde cobertura o cambia de wifi a datos, la sesión
  sigue en el servidor y al volver se reconecta y aparece tal cual.
- **Agentes**: ver qué agentes de código (Claude Code, Codex…) están trabajando en cada servidor y
  recibir una notificación cuando uno te necesita.
- **Servidores sin mterm**: shell SSH normal, con la emulación VT de mterm en el móvil.
- **Sin terminal local**, a propósito.

Estado: núcleo en Rust hecho y probado desde el PC (`mterm-probe`); la app Android está por hacer.
Ver [docs/DESIGN.md](docs/DESIGN.md) y [docs/ROADMAP.md](docs/ROADMAP.md).
