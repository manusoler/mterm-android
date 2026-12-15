//! La lógica del puente, sin JNI: se puede probar en el PC.

use mterm_mobile_core::daemon::{self, Attached};
use mterm_mobile_core::protocol::{self, Command, Dir, PaneId};
use mterm_mobile_core::screen::{Snapshot, Theme};
use mterm_mobile_core::ssh::append_key_script;
use mterm_mobile_core::shell::{self, Shell, SHELL_PANE};
use mterm_mobile_core::ssh::{Auth, ConnectError, HostKeyPolicy, HostKeyProblem, Remote, Server, Upload, UploadError};
use mterm_mobile_core::{keys, Update};
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;
use tokio::runtime::Runtime;
use tokio::sync::mpsc;

pub fn rt() -> &'static Runtime {
    static RT: OnceLock<Runtime> = OnceLock::new();
    RT.get_or_init(|| tokio::runtime::Builder::new_multi_thread().worker_threads(2).thread_name("mterm-net").enable_all().build().expect("runtime de tokio"))
}

/// Error con tipo, para que la interfaz sepa qué ofrecer.
#[derive(Debug, PartialEq)]
pub struct Failure {
    pub kind: &'static str,
    pub detail: String,
}

impl Failure {
    pub fn other(e: impl std::fmt::Display) -> Self {
        Failure { kind: "error", detail: e.to_string() }
    }
}

impl From<anyhow::Error> for Failure {
    fn from(e: anyhow::Error) -> Self {
        Failure::other(format!("{e:#}"))
    }
}

pub type Res<T> = Result<T, Failure>;

// ───────────────────────────── Claves ─────────────────────────────

pub fn generate_key(comment: &str) -> Res<String> {
    Ok(keys::to_openssh(&keys::generate(comment)?)?)
}

/// Una privada importada (quizá con frase) en OpenSSH sin cifrar: la app la
/// guarda cifrada con el Keystore, no con la frase.
pub fn normalize_key(pem: &str, passphrase: Option<&str>) -> Res<String> {
    Ok(keys::to_openssh(&keys::from_openssh(pem, passphrase)?)?)
}

/// Opciones con las que se recomienda dar de alta la clave del móvil (ADR 0004).
pub const KEY_OPTIONS: &str = "no-agent-forwarding,no-X11-forwarding,no-port-forwarding";

/// Línea para `authorized_keys`; con `restricted`, precedida de [`KEY_OPTIONS`].
pub fn public_line(pem: &str, passphrase: Option<&str>, restricted: bool) -> Res<String> {
    let line = keys::public_line(&keys::from_openssh(pem, passphrase)?)?;
    Ok(if restricted { format!("{KEY_OPTIONS} {line}") } else { line })
}

/// Comando para pegar en una shell del servidor que añade la línea (si no estaba).
/// La línea va entre comillas de shell: el comentario de una clave importada puede
/// llevar un apóstrofo («manu's portátil») o algo peor.
pub fn install_command(line: &str) -> String {
    format!("mkdir -p ~/.ssh && chmod 700 ~/.ssh && {}", append_key_script(line))
}

// ───────────────────────────── Servidores ─────────────────────────────

/// Una conexión SSH y, cuando se han preguntado, las capacidades de su daemon.
/// Conexión con un servidor, con sus capacidades (una consulta por conexión, compartida por
/// quien la pida a la vez) y la versión de mterm, una vez sabidas.
pub struct RemoteH(pub Remote, tokio::sync::OnceCell<Vec<String>>, OnceLock<String>);

pub struct ConnectArgs<'a> {
    pub host: &'a str,
    pub port: u16,
    pub user: &'a str,
    pub key_pem: Option<&'a str>,
    pub password: Option<&'a str>,
    pub known_hosts: &'a str,
    pub accept: Option<&'a str>,
}

pub fn connect(a: ConnectArgs) -> Res<RemoteH> {
    let auth = match (a.key_pem, a.password) {
        (_, Some(pw)) => Auth::Password(pw.to_string()),
        (Some(pem), None) => Auth::Key(Arc::new(keys::from_openssh(pem, None)?)),
        (None, None) => return Err(Failure::other("falta la clave o la contraseña")),
    };
    let server = Server { host: a.host.trim().to_string(), port: a.port, user: a.user.trim().to_string() };
    let policy = HostKeyPolicy { known_hosts: a.known_hosts.into(), accept: a.accept.map(str::to_string) };
    rt().block_on(Remote::connect(&server, auth, policy)).map(|r| RemoteH(r, tokio::sync::OnceCell::new(), OnceLock::new())).map_err(|e| match e {
        // «huella tipo»: la huella (sin espacios) es lo que se devuelve en `accept`; el tipo,
        // para decir contra qué fichero del servidor compararla.
        ConnectError::HostKey(HostKeyProblem::Unknown { fingerprint, key_type }) => Failure { kind: "hostkey-unknown", detail: format!("{fingerprint} {key_type}") },
        ConnectError::HostKey(HostKeyProblem::Changed { fingerprint, key_type }) => Failure { kind: "hostkey-changed", detail: format!("{fingerprint} {key_type}") },
        ConnectError::AuthRejected => Failure { kind: "auth", detail: "el servidor rechazó la autenticación".into() },
        ConnectError::Other(e) => e.into(),
    })
}

impl RemoteH {
    /// Versión de mterm en el servidor (`None` si no lo tiene). Una vez hallada
    /// se recuerda para la conexión: cada pregunta es un `exec` con su ida y
    /// vuelta. Si no está, se vuelve a mirar (puede instalarse entretanto).
    pub fn mterm_version(&self) -> Res<Option<String>> {
        if let Some(v) = self.2.get() {
            return Ok(Some(v.clone()));
        }
        let v = rt().block_on(self.0.mterm_version())?;
        Ok(v.map(|v| self.2.get_or_init(|| v).clone()))
    }

    pub fn list_sessions(&self) -> Res<String> {
        let list = rt().block_on(async { daemon::list_sessions(self.0.proxy().await?).await })?;
        serde_json::to_string(&list).map_err(Failure::other)
    }

    pub fn list_agents(&self) -> Res<String> {
        let list = rt().block_on(async { daemon::list_agents(self.0.proxy().await?).await })?;
        serde_json::to_string(&agents_json(&list)).map_err(Failure::other)
    }

    pub fn install_key(&self, line: &str) -> Res<()> {
        Ok(rt().block_on(self.0.install_key(line))?)
    }

    /// Ejecuta un comando; su salida si termina bien, si no, error con su stderr.
    pub fn exec(&self, command: &str) -> Res<String> {
        let out = rt().block_on(self.0.exec(command))?;
        if out.status != Some(0) {
            let err = String::from_utf8_lossy(&out.stderr);
            // Recortado: el stderr puede ser de hasta 1 MiB y acaba en un diálogo.
            return Err(Failure::other(format!("salió con {:?}: {}", out.status, mterm_mobile_core::daemon::clip(err.trim()))));
        }
        Ok(String::from_utf8_lossy(&out.stdout).into_owned())
    }

    pub fn is_closed(&self) -> bool {
        self.0.is_closed()
    }

    pub fn close(&self) {
        rt().block_on(self.0.close());
    }

    /// Capacidades del daemon (`single-pane`, `watch-agents`…), preguntadas una
    /// vez por conexión. Vacío con un daemon anterior a ellas.
    pub fn features(&self) -> Res<Vec<String>> {
        Ok(rt().block_on(self.features_async())?)
    }

    /// Si dos las piden a la vez (la terminal y el vigilante tras reconectar), va una sola
    /// consulta y la otra espera su respuesta.
    async fn features_async(&self) -> anyhow::Result<Vec<String>> {
        self.1.get_or_try_init(|| async { daemon::features(self.0.proxy().await?).await }).await.cloned()
    }

    async fn has(&self, feature: &str) -> anyhow::Result<bool> {
        Ok(self.features_async().await?.iter().any(|f| f == feature))
    }

    /// Agentes en directo. Error `unsupported` si el daemon no sabe: entonces
    /// toca preguntar con `list_agents` de vez en cuando.
    pub fn watch_agents(&self) -> Res<WatchH> {
        if !rt().block_on(self.has(protocol::FEATURE_WATCH_AGENTS))? {
            return Err(Failure { kind: "unsupported", detail: "el daemon no avisa de los cambios en los agentes".into() });
        }
        let (tx, rx) = mpsc::unbounded_channel();
        let stream = rt().block_on(self.0.proxy())?;
        let task = rt().spawn(async move { daemon::watch_agents(stream, tx).await });
        Ok(WatchH { rx: Mutex::new(rx), task, wake: tokio::sync::Notify::new() })
    }

    pub fn attach(&self, session: &str, cols: u16, rows: u16) -> Res<ConnH> {
        let (tx, rx) = mpsc::unbounded_channel();
        let a = rt().block_on(async {
            // En un móvil no caben splits: un pane por pestaña, si el daemon sabe. Se pregunta
            // a la vez que se abre el canal del attach (el modo se pide tras el Welcome): en
            // serie eran unas tres idas y vueltas más en cada reconexión.
            let (features, stream) = tokio::join!(self.features_async(), self.0.proxy());
            let caps = daemon::Caps::from_features(&features?);
            daemon::attach(stream?, session, cols, rows, caps, tx).await
        })?;
        Ok(ConnH::new(Kind::Mterm(a), rx))
    }

    pub fn open_shell(&self, cols: u16, rows: u16) -> Res<ConnH> {
        let (tx, rx) = mpsc::unbounded_channel();
        let sh = rt().block_on(shell::open(&self.0, cols, rows, tx))?;
        Ok(ConnH::new(Kind::Shell(sh), rx))
    }

    /// Empieza a subir un fichero a la carpeta `dir` del servidor. Error `exists` si ya hay
    /// uno con ese nombre y no se pidió `overwrite`.
    pub fn upload(&self, dir: &str, name: &str, overwrite: bool) -> Res<UploadH> {
        match rt().block_on(self.0.upload_start(dir, name, overwrite)) {
            Ok(up) => Ok(UploadH { path: up.path().to_string(), up: tokio::sync::Mutex::new(Some(up)) }),
            Err(UploadError::Exists(name)) => Err(Failure { kind: "exists", detail: name }),
            Err(UploadError::Other(e)) => Err(e.into()),
        }
    }
}

/// Una subida en marcha (`RemoteH::upload`): la app manda los trozos y al final la cierra.
pub struct UploadH {
    /// Ruta absoluta de destino en el servidor.
    pub path: String,
    /// `None` cuando ya terminó, bien o mal.
    up: tokio::sync::Mutex<Option<Upload>>,
}

impl UploadH {
    /// Manda un trozo; bloquea mientras el servidor no dé abasto.
    pub fn write(&self, data: &[u8]) -> Res<()> {
        rt().block_on(async {
            let mut g = self.up.lock().await;
            let up = g.as_mut().ok_or_else(|| Failure::other("la subida ya terminó"))?;
            Ok(up.write(data).await?)
        })
    }

    /// Da la subida por entera: el servidor comprueba el tamaño y le pone su nombre.
    pub fn finish(&self) -> Res<String> {
        rt().block_on(async {
            let up = self.up.lock().await.take().ok_or_else(|| Failure::other("la subida ya terminó"))?;
            Ok(up.finish().await?)
        })
    }

    /// Si no llegó a terminar, la cancela y borra lo que hubiera llegado.
    pub fn close(&self) {
        rt().block_on(async {
            if let Some(up) = self.up.lock().await.take() {
                up.abort().await;
            }
        })
    }
}

/// `AgentInfo` para la interfaz: el estado como texto plano y con su etiqueta e icono.
pub fn agents_json(list: &[mterm_mobile_core::protocol::AgentInfo]) -> Value {
    use mterm_mobile_core::protocol::AgentState;
    Value::Array(
        list.iter()
            .map(|a| {
                let state = match a.state {
                    AgentState::Starting => "starting",
                    AgentState::Working => "working",
                    AgentState::NeedsInput => "needs-input",
                    AgentState::Idle => "idle",
                    AgentState::Exited { code: Some(c) } if c != 0 => "error",
                    AgentState::Exited { .. } => "exited",
                };
                json!({
                    "pane": a.pane, "session": a.session, "profile": a.profile, "state": state,
                    "label": a.state.label(), "icon": a.state.icon().to_string(), "urgency": a.state.urgency(),
                    "since_ms": a.since_ms, "detail": a.detail, "project": a.project, "cwd": a.cwd,
                    "branch": a.branch, "worktree": a.worktree,
                })
            })
            .collect(),
    )
}

/// Observador de agentes (`RemoteH::watch_agents`).
pub struct WatchH {
    rx: Mutex<mpsc::UnboundedReceiver<Vec<mterm_mobile_core::protocol::AgentInfo>>>,
    task: tokio::task::JoinHandle<anyhow::Result<()>>,
    wake: tokio::sync::Notify,
}

impl WatchH {
    /// Espera hasta `timeout` a la próxima lista (la última si llegaron varias),
    /// en el mismo JSON que `list_agents`. `Ok(None)`: nada nuevo. Error: la
    /// conexión se cortó.
    pub fn poll(&self, timeout: Duration) -> Res<Option<String>> {
        let mut rx = self.rx.lock().unwrap();
        let got = rt().block_on(async {
            tokio::select! {
                r = tokio::time::timeout(timeout, rx.recv()) => Some(r),
                _ = self.wake.notified() => None,
            }
        });
        let Some(got) = got else { return Ok(None) };
        let mut last = match got {
            Err(_) => return Ok(None),
            Ok(None) => return Err(Failure::other("se cortó la conexión con el daemon")),
            Ok(Some(list)) => list,
        };
        while let Ok(list) = rx.try_recv() {
            last = list;
        }
        Ok(Some(agents_json(&last).to_string()))
    }

    pub fn close(&self) {
        self.task.abort();
    }

    /// Hace volver al `poll` en curso (o al próximo) con `Ok(None)`: así el plazo puede ser
    /// largo sin que cancelar el vigilante tenga que esperarlo.
    pub fn wake(&self) {
        self.wake.notify_one();
    }
}

// ───────────────────────────── Conexiones ─────────────────────────────

pub enum Kind {
    Mterm(Attached),
    Shell(Shell),
}

pub struct ConnH {
    pub kind: Kind,
    rx: Mutex<mpsc::UnboundedReceiver<Update>>,
    theme: Theme,
    /// Despierta un `poll` en curso al cerrar ([`ConnH::wake`]): así puede esperar mucho sin sondear.
    closed: tokio::sync::Notify,
    /// Shell sin mterm: cuántas filas hacia atrás se mira el historial y cuánto medía este
    /// al fijarlas, para que lo que llega nuevo no mueva lo que se está leyendo.
    shell_view: Mutex<(usize, usize)>,
    /// Último directorio que anunció cada pane por OSC 7 (los shells que lo hacen).
    cwds: Mutex<std::collections::HashMap<PaneId, String>>,
}

impl ConnH {
    fn new(kind: Kind, rx: mpsc::UnboundedReceiver<Update>) -> Self {
        ConnH { kind, rx: Mutex::new(rx), theme: Theme::default(), closed: tokio::sync::Notify::new(), shell_view: Mutex::new((0, 0)), cwds: Mutex::default() }
    }

    pub fn input(&self, data: Vec<u8>) {
        match &self.kind {
            Kind::Mterm(a) => a.input(data),
            Kind::Shell(s) => s.input(data),
        }
    }

    pub fn resize(&self, cols: u16, rows: u16) {
        match &self.kind {
            Kind::Mterm(a) => a.resize(cols, rows),
            Kind::Shell(s) => s.resize(cols, rows),
        }
    }

    /// Primer plano (`true`) o segundo plano.
    pub fn set_active(&self, active: bool) {
        if let Kind::Mterm(a) = &self.kind {
            if active { a.activate() } else { a.deactivate() }
        }
    }

    /// Comando de mterm por nombre (`tab.new`, `pane.focus_id 3`, `view.scroll -5`…).
    /// `false` si no se entiende o la conexión es un shell.
    pub fn command(&self, text: &str) -> bool {
        let a = match &self.kind {
            Kind::Mterm(a) => a,
            Kind::Shell(sh) => return self.shell_scroll(sh, text),
        };
        match parse_command(text) {
            Some(c) => {
                a.command(c);
                true
            }
            None => false,
        }
    }

    /// El historial de un shell sin mterm se recorre aquí (`view.scroll`, `view.scroll_page`,
    /// `view.bottom`): el daemon no interviene.
    fn shell_scroll(&self, sh: &Shell, text: &str) -> bool {
        let t = sh.term.lock().unwrap();
        let (len, rows) = (t.scrollback().len(), t.grid().lines);
        let mut v = self.shell_view.lock().unwrap();
        let now = shell_offset(*v, len);
        let next = match parse_command(text) {
            Some(Command::Scroll(n)) => now as i64 + n as i64,
            Some(Command::ScrollPage(n)) => now as i64 + n as i64 * rows.saturating_sub(1).max(1) as i64,
            Some(Command::ScrollToBottom) => 0,
            _ => return false,
        };
        *v = (next.clamp(0, len as i64) as usize, len);
        true
    }

    pub fn close(&self) {
        match &self.kind {
            Kind::Mterm(a) => a.detach(),
            Kind::Shell(s) => s.close(),
        }
        self.wake();
    }

    /// Hace volver al `poll` en curso (o al próximo) sin esperar a su plazo.
    pub fn wake(&self) {
        // `notify_one` guarda el aviso si nadie espera aún.
        self.closed.notify_one();
    }

    pub fn is_shell(&self) -> bool {
        matches!(self.kind, Kind::Shell(_))
    }

    /// Espera hasta `timeout` a que pase algo y devuelve todo lo pendiente, en
    /// JSON y resumido (varias pantallas del mismo pane cuentan como una).
    /// `None`: no pasó nada (o lo despertó [`ConnH::wake`]).
    pub fn poll(&self, timeout: Duration) -> Option<String> {
        let mut rx = self.rx.lock().unwrap();
        let first = rt().block_on(async {
            tokio::select! {
                r = tokio::time::timeout(timeout, rx.recv()) => r.ok(),
                () = self.closed.notified() => None,
            }
        });
        let mut pending = match first {
            None => return None,
            Some(None) => vec![Update::Disconnected(None)],
            Some(Some(u)) => vec![u],
        };
        while let Ok(u) = rx.try_recv() {
            pending.push(u);
        }
        let mut screens = BTreeSet::new();
        let mut out = Vec::new();
        for u in pending {
            match u {
                Update::Screen { pane, .. } => {
                    screens.insert(pane);
                }
                Update::Event { pane, event: mterm_mobile_core::protocol::TermEvent::Cwd(url) } => {
                    if let Some(dir) = daemon::osc7_path(&url) {
                        let mut cwds = self.cwds.lock().unwrap();
                        if cwds.len() > 256 {
                            cwds.clear(); // panes inventados: que no crezca sin fin
                        }
                        cwds.insert(pane, dir);
                    }
                }
                other => out.push(update_json(other)),
            }
        }
        out.extend(screens.into_iter().map(|p| json!({"t": "screen", "pane": p})));
        Some(Value::Array(out).to_string())
    }

    /// Foto de un pane (0 = el enfocado) para pintar.
    pub fn snapshot(&self, pane: PaneId) -> Option<Snapshot> {
        match &self.kind {
            Kind::Mterm(a) => {
                let v = a.view.lock().unwrap();
                let pane = if pane == 0 { v.layout.focus } else { pane };
                v.panes.get(&pane).map(|r| Snapshot::from_replica(&self.theme, r))
            }
            Kind::Shell(s) => {
                let t = s.term.lock().unwrap();
                let offset = shell_offset(*self.shell_view.lock().unwrap(), t.scrollback().len());
                Some(Snapshot::from_terminal_scrolled(&self.theme, &t, offset))
            }
        }
    }

    pub fn host(&self) -> Option<String> {
        match &self.kind {
            Kind::Mterm(a) => Some(a.host.clone()),
            Kind::Shell(_) => None,
        }
    }

    /// Directorio del pane que se ve, si se sabe: con mterm lo dice el daemon (o el agente
    /// del pane); si no, y en un shell SSH, lo último que anunció el shell por OSC 7.
    pub fn cwd(&self) -> Option<String> {
        let pane = match &self.kind {
            Kind::Mterm(a) => {
                if let Some(dir) = rt().block_on(a.pane_cwd()) {
                    return Some(dir);
                }
                a.view.lock().unwrap().layout.focus
            }
            Kind::Shell(_) => SHELL_PANE,
        };
        self.cwds.lock().unwrap().get(&pane).cloned()
    }
}

/// Lo que la paleta entiende y además lo que la app manda con números.
pub fn parse_command(text: &str) -> Option<Command> {
    let (head, arg) = text.trim().split_once(' ').unwrap_or((text.trim(), ""));
    let arg = arg.trim();
    match head {
        "pane.focus_id" => arg.parse().ok().map(Command::FocusPane),
        "pane.focus" => match arg {
            "left" => Some(Dir::Left),
            "right" => Some(Dir::Right),
            "up" => Some(Dir::Up),
            "down" => Some(Dir::Down),
            _ => None,
        }
        .map(Command::Focus),
        "view.scroll" => arg.parse().ok().map(Command::Scroll),
        "view.scroll_page" => arg.parse().ok().map(Command::ScrollPage),
        "view.bottom" => Some(Command::ScrollToBottom),
        "tab.close_at" => arg.parse::<u32>().ok().map(Command::CloseTabAt),
        _ => mterm_mobile_core::protocol::keymap::parse_palette(text),
    }
}

/// Filas hacia atrás de ahora en el historial de un shell: las fijadas más las que han
/// entrado desde entonces (sin pasar de su principio). Fijadas en 0, se sigue el final.
fn shell_offset((offset, len_then): (usize, usize), len_now: usize) -> usize {
    if offset == 0 { 0 } else { (offset + len_now.saturating_sub(len_then)).min(len_now) }
}

fn update_json(u: Update) -> Value {
    use mterm_mobile_core::protocol::TermEvent;
    match u {
        Update::Layout(l) => json!({"t": "layout", "layout": l}),
        Update::Screen { pane, .. } => json!({"t": "screen", "pane": pane}),
        Update::Event { pane, event } => match event {
            TermEvent::Bell => json!({"t": "bell", "pane": pane}),
            TermEvent::Title(title) => json!({"t": "title", "pane": pane, "title": title}),
            TermEvent::Notification { title, body } => json!({"t": "notification", "pane": pane, "title": title, "body": body}),
            TermEvent::Clipboard { data, .. } => json!({"t": "clipboard", "pane": pane, "base64": data}),
            _ => json!({"t": "other", "pane": pane}),
        },
        Update::Notice(text) => json!({"t": "notice", "text": text}),
        Update::Agents(list) => json!({"t": "agents", "agents": agents_json(&list)}),
        Update::PaneExited { pane, exit_code } => json!({"t": "exited", "pane": pane, "code": exit_code}),
        Update::SessionEnded => json!({"t": "ended"}),
        Update::PaneNav(n) => json!({"t": "panenav", "nav": n}),
        Update::Disconnected(error) => json!({"t": "disconnected", "error": error}),
    }
}

/// Número de enteros de cabecera de [`pack`].
pub const HEADER: usize = 8;

/// Una `Snapshot` en un solo `int[]` (un cruce JNI): cabecera
/// `[cols, rows, fila cursor (-1 = oculto), col cursor, flags, scroll_offset, scrollback_len, 0]`
/// y después, `cols × rows` de cada: caracteres, fg, bg, atributos.
pub fn pack(s: &Snapshot) -> Vec<i32> {
    let n = s.cols as usize * s.rows as usize;
    let mut v = Vec::with_capacity(HEADER + 4 * n);
    let (cr, cc) = s.cursor.map(|(r, c)| (r as i32, c as i32)).unwrap_or((-1, -1));
    v.extend([s.cols as i32, s.rows as i32, cr, cc, s.flags as i32, s.scroll_offset as i32, s.scrollback_len as i32, 0]);
    v.extend(s.chars.iter().map(|&c| c as i32));
    v.extend(s.fg.iter().map(|&c| c as i32));
    v.extend(s.bg.iter().map(|&c| c as i32));
    v.extend(s.attrs.iter().map(|&a| a as i32));
    v
}

/// Pantalla de muestra (vista previa del tema y la letra en Ajustes): `bytes`
/// pasados por la emulación VT de mterm, sin conexión.
pub fn preview(bytes: &[u8], cols: u16, rows: u16) -> Vec<i32> {
    let mut t = vt::Terminal::new(cols.max(1).into(), rows.max(1).into());
    t.feed(bytes);
    pack(&Snapshot::from_terminal(&Theme::default(), &t))
}

/// Pane de un shell, por si la interfaz lo necesita.
pub const SHELL: PaneId = SHELL_PANE;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn el_historial_del_shell_no_se_mueve_con_lo_nuevo() {
        // Al final se sigue el final.
        assert_eq!(shell_offset((0, 100), 150), 0);
        // 10 hacia atrás con 100 en el historial; entran 5 más: 15 para ver lo mismo.
        assert_eq!(shell_offset((10, 100), 105), 15);
        // Sin pasar del principio (el historial ya está lleno y no crece).
        assert_eq!(shell_offset((10, 100), 100), 10);
        assert_eq!(shell_offset((100, 100), 120), 120);
    }

    #[test]
    fn comandos() {
        assert_eq!(parse_command("pane.focus_id 3"), Some(Command::FocusPane(3)));
        assert_eq!(parse_command("pane.focus right"), Some(Command::Focus(Dir::Right)));
        assert_eq!(parse_command("pane.focus norte"), None);
        assert_eq!(parse_command("view.scroll -5"), Some(Command::Scroll(-5)));
        assert_eq!(parse_command("tab.new"), Some(Command::NewTab));
        assert_eq!(parse_command("tab.goto 2"), Some(Command::GotoTab(1)));
        assert_eq!(parse_command("nada de nada"), None);
    }

    #[test]
    fn claves_y_lineas() {
        let pem = generate_key("yo@movil").unwrap();
        let line = public_line(&pem, None, true).unwrap();
        assert!(line.starts_with(&format!("{KEY_OPTIONS} ssh-ed25519 ")), "{line}");
        assert!(install_command(&line).contains(&format!("printf '%s\\n' '{line}' >> \"$f\"")));
    }

    #[test]
    fn comando_de_instalacion_con_apostrofo() {
        let line = "ssh-ed25519 AAAA x' ; touch INYECTADO ; echo '";
        let cmd = install_command(line);
        // Ejecutado de verdad: añade la línea tal cual y no ejecuta nada más.
        let home = std::env::temp_dir().join(format!("mterm-install-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&home);
        std::fs::create_dir_all(&home).unwrap();
        let st = std::process::Command::new("sh").arg("-c").arg(&cmd).env("HOME", &home).current_dir(&home).status().unwrap();
        assert!(st.success(), "{cmd}");
        assert!(!home.join("INYECTADO").exists(), "{cmd}");
        let keys = std::fs::read_to_string(home.join(".ssh/authorized_keys")).unwrap();
        assert_eq!(keys, format!("{line}\n"));
        // Y la segunda vez no la repite.
        std::process::Command::new("sh").arg("-c").arg(&cmd).env("HOME", &home).status().unwrap();
        assert_eq!(std::fs::read_to_string(home.join(".ssh/authorized_keys")).unwrap(), format!("{line}\n"));
        let _ = std::fs::remove_dir_all(&home);
    }

    #[test]
    fn comando_de_instalacion_sin_salto_final_en_cada_shell() {
        // Se pega en la shell del usuario: tiene que valer en sh, bash y zsh.
        let prev = "ssh-ed25519 AAAAprevia manu@portatil";
        let line = r"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample yo@pc\cosa";
        let cmd = install_command(line);
        for shell in ["sh", "bash", "zsh"] {
            let home = std::env::temp_dir().join(format!("mterm-install-nl-{shell}-{}", std::process::id()));
            let _ = std::fs::remove_dir_all(&home);
            std::fs::create_dir_all(home.join(".ssh")).unwrap();
            std::fs::write(home.join(".ssh/authorized_keys"), prev).unwrap();
            let run = || std::process::Command::new(shell).arg("-c").arg(&cmd).env("HOME", &home).status();
            let Ok(st) = run() else { continue }; // esa shell no está instalada
            assert!(st.success(), "{shell}: {cmd}");
            run().unwrap();
            let got = std::fs::read_to_string(home.join(".ssh/authorized_keys")).unwrap();
            let _ = std::fs::remove_dir_all(&home);
            assert_eq!(got, format!("{prev}\n{line}\n"), "{shell}");
        }
    }

    #[test]
    fn comando_de_instalacion_con_otras_opciones_avisa_sin_cerrar_el_shell() {
        // La misma clave ya está sin restricciones: no se añade, avisa y el shell sigue vivo
        // (lo que venga detrás en el shell pegado se ejecuta).
        let blob = "AAAAC3NzaC1lZDI1NTE5AAAAIExample";
        let prev = format!("ssh-ed25519 {blob} movil\n");
        let cmd = format!("{}; echo \"sigue $?\"", install_command(&format!("restrict ssh-ed25519 {blob} movil")));
        for shell in ["sh", "bash", "zsh"] {
            let home = std::env::temp_dir().join(format!("mterm-install-op-{shell}-{}", std::process::id()));
            let _ = std::fs::remove_dir_all(&home);
            std::fs::create_dir_all(home.join(".ssh")).unwrap();
            std::fs::write(home.join(".ssh/authorized_keys"), &prev).unwrap();
            let Ok(out) = std::process::Command::new(shell).arg("-c").arg(&cmd).env("HOME", &home).output() else { continue };
            let got = std::fs::read_to_string(home.join(".ssh/authorized_keys")).unwrap();
            let _ = std::fs::remove_dir_all(&home);
            assert_eq!(String::from_utf8_lossy(&out.stdout), "sigue 3\n", "{shell}");
            assert!(String::from_utf8_lossy(&out.stderr).contains("otras opciones"), "{shell}");
            assert_eq!(got, prev, "{shell}");
        }
    }

    #[test]
    fn vista_previa() {
        let p = preview(b"\x1b[32mok\x1b[0m", 4, 1);
        assert_eq!(&p[..2], &[4, 1]);
        assert_eq!(p[HEADER], 'o' as i32);
    }

    /// El vigilante espera listas con un plazo largo: `wake` lo hace volver enseguida, sin error.
    #[test]
    fn wake_despierta_al_poll_del_vigilante() {
        let (tx, rx) = mpsc::unbounded_channel();
        let w = std::sync::Arc::new(WatchH {
            rx: Mutex::new(rx),
            task: rt().spawn(async { std::future::pending::<anyhow::Result<()>>().await }),
            wake: tokio::sync::Notify::new(),
        });
        let w2 = w.clone();
        let t = std::time::Instant::now();
        let waker = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(100));
            w2.wake();
        });
        assert!(matches!(w.poll(Duration::from_secs(60)), Ok(None)));
        assert!(t.elapsed() < Duration::from_secs(5));
        waker.join().unwrap();
        // Y las listas siguen llegando como antes.
        tx.send(Vec::new()).unwrap();
        assert_eq!(w.poll(Duration::from_secs(1)).unwrap().as_deref(), Some("[]"));
        w.close();
    }

    #[test]
    fn empaquetado() {
        let s = Snapshot { cols: 2, rows: 1, chars: vec![65, 66], fg: vec![1, 2], bg: vec![3, 4], attrs: vec![0, 1], cursor: Some((0, 1)), flags: 3, ..Default::default() };
        assert_eq!(pack(&s), vec![2, 1, 0, 1, 3, 0, 0, 0, 65, 66, 1, 2, 3, 4, 0, 1]);
    }

    #[test]
    fn servidor_que_no_existe() {
        let dir = std::env::temp_dir().join("mterm-jni-test-kh");
        let err = connect(ConnectArgs { host: "127.0.0.1", port: 1, user: "x", key_pem: None, password: Some("x"), known_hosts: dir.to_str().unwrap(), accept: None }).err().unwrap();
        assert_eq!(err.kind, "error");
    }
}
