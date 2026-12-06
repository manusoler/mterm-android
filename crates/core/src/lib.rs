//! Núcleo de mterm para Android: todo lo que no es interfaz.
//!
//! - [`ssh`]: conexión SSH propia (russh), autenticación y `known_hosts` con
//!   confianza en el primer uso.
//! - [`daemon`]: cliente del protocolo de mterm por un canal `mterm proxy`:
//!   listar sesiones y agentes, y conectarse a una sesión (réplica por pane).
//! - [`shell`]: respaldo para servidores sin mterm: shell SSH normal con la
//!   emulación VT de mterm corriendo en el móvil.
//! - [`screen`]: lo que la interfaz necesita para pintar (celdas con color ya
//!   resuelto), igual venga de una réplica o del emulador local.
//! - [`keys`]: la clave del dispositivo (ed25519).
//!
//! La interfaz (Kotlin) habla con esto por JNI; el binario `mterm-probe` lo
//! usa desde el PC para probarlo contra servidores de verdad.

pub mod daemon;
pub mod keys;
pub mod screen;
pub mod shell;
pub mod ssh;

pub use protocol;

/// Lo que cambió en una conexión (sesión de mterm o shell). La interfaz lo
/// recibe por un canal y, si toca, pide una [`screen::Snapshot`] para repintar.
#[derive(Debug, Clone, PartialEq)]
pub enum Update {
    /// Disposición de la sesión (pestañas, panes, foco).
    Layout(protocol::Layout),
    /// Filas que cambiaron en la pantalla de un pane.
    Screen { pane: protocol::PaneId, rows: Vec<u16> },
    /// Un programa tocó la campana, cambió el título, pidió una notificación…
    Event { pane: protocol::PaneId, event: protocol::TermEvent },
    /// Aviso del daemon para enseñar al usuario.
    Notice(String),
    Agents(Vec<protocol::AgentInfo>),
    PaneExited { pane: protocol::PaneId, exit_code: Option<i32> },
    /// La sesión ya no tiene panes.
    SessionEnded,
    /// Con un pane por pestaña: dónde está el enfocado entre los de su pestaña.
    PaneNav(protocol::PaneNav),
    /// Se cortó la conexión (red, servidor, daemon caído). `None`: cierre limpio.
    Disconnected(Option<String>),
}
