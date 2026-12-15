//! Cliente del protocolo de mterm sobre cualquier flujo de bytes: en la app,
//! un canal SSH con `mterm proxy`; en los tests, un `tokio::io::duplex`.
//!
//! Es lo mismo que hace `mterm-gui --ssh`: el daemon del servidor tiene el
//! grid autoritativo y nos manda diffs; aquí se aplican a una réplica por pane
//! y la interfaz pinta la réplica. Las sesiones sobreviven a que el móvil se
//! duerma o cambie de red: al volver basta con conectarse otra vez.

use crate::Update;
use anyhow::{Result, bail};
use protocol::replica::Replica;
use protocol::{AgentInfo, ClientMsg, Command, Layout, PaneId, ServerMsg, SessionInfo, TermEvent, PROTOCOL_VERSION};
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use tokio::io::{AsyncRead, AsyncWrite, BufReader};
use tokio::sync::mpsc;

/// Lo que se sabe de la sesión: compartido entre el hilo de red, que lo
/// actualiza, y la interfaz, que lo lee para pintar.
#[derive(Debug, Default)]
pub struct View {
    pub layout: Layout,
    pub panes: HashMap<PaneId, Replica>,
    pub agents: Vec<AgentInfo>,
}

/// Una sesión de mterm a la que estamos conectados.
pub struct Attached {
    /// Máquina del daemon, según él mismo.
    pub host: String,
    pub session: String,
    pub view: Arc<Mutex<View>>,
    tx: mpsc::UnboundedSender<ClientMsg>,
    /// Quién espera la respuesta a un `PaneCwd`, por orden de pregunta. `None`: el daemon
    /// no sabe contestarla (y preguntársela cortaría la conexión).
    cwd_asks: Option<CwdAsks>,
}

type CwdAsks = Arc<Mutex<std::collections::VecDeque<tokio::sync::oneshot::Sender<Option<String>>>>>;

/// Plazo para que el daemon diga el directorio de un pane.
const CWD_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(3);
/// Una ruta más larga que esto no se toma por buena (`PATH_MAX` en Linux).
const MAX_PATH: usize = 4096;

impl Attached {
    /// Enviar sin esperar (se puede llamar desde el hilo de la interfaz).
    /// Si la conexión ya murió no pasa nada: llegará `Update::Disconnected`.
    pub fn send(&self, msg: ClientMsg) {
        let _ = self.tx.send(msg);
    }

    /// Teclas para el pane enfocado.
    pub fn input(&self, data: Vec<u8>) {
        self.send(ClientMsg::Input { pane: protocol::FOCUSED_PANE, data });
    }

    pub fn resize(&self, cols: u16, rows: u16) {
        self.send(ClientMsg::Resize { cols, rows });
    }

    pub fn command(&self, cmd: Command) {
        self.send(ClientMsg::Command(cmd));
    }

    /// Volver a primer plano: este cliente pasa a mandar en el tamaño (ADR 0009 de mterm).
    pub fn activate(&self) {
        self.send(ClientMsg::Activate);
    }

    /// La app pasó a segundo plano: que el daemon no piense que lo estamos mirando.
    pub fn deactivate(&self) {
        self.send(ClientMsg::Deactivate);
    }

    pub fn detach(&self) {
        self.send(ClientMsg::Detach);
    }

    /// Directorio en el que está el pane enfocado, para proponer dónde dejar un fichero que
    /// se sube. Primero se le pregunta al daemon (capacidad `pane-cwd`: lo lee del proceso
    /// del pane); si no sabe o no contesta, el de su agente, si el pane tiene uno.
    pub async fn pane_cwd(&self) -> Option<String> {
        if let Some(asks) = &self.cwd_asks {
            let (tx, rx) = tokio::sync::oneshot::channel();
            {
                let mut q = asks.lock().unwrap();
                // Las que se cansaron de esperar ya no cuentan.
                q.retain(|w| !w.is_closed());
                q.push_back(tx);
            }
            self.send(ClientMsg::PaneCwd);
            if let Ok(Ok(Some(dir))) = tokio::time::timeout(CWD_TIMEOUT, rx).await {
                return Some(dir);
            }
        }
        let v = self.view.lock().unwrap();
        let focus = v.layout.focus;
        v.agents.iter().find(|a| a.pane == focus && a.session == self.session).map(|a| a.cwd.clone()).filter(|d| d.starts_with('/'))
    }
}

/// La ruta de un aviso OSC 7 (`file://máquina/ruta`, con `%XX`; algunos shells mandan la
/// ruta sin más). `None` si no es una ruta absoluta.
pub fn osc7_path(s: &str) -> Option<String> {
    let path = match s.strip_prefix("file://") {
        Some(rest) => &rest[rest.find('/')?..],
        None => s,
    };
    if !path.starts_with('/') || path.len() > MAX_PATH {
        return None;
    }
    let (mut out, bytes, mut i) = (Vec::with_capacity(path.len()), path.as_bytes(), 0);
    while i < bytes.len() {
        let hex = |b: u8| (b as char).to_digit(16);
        match (bytes[i], bytes.get(i + 1).copied().and_then(hex), bytes.get(i + 2).copied().and_then(hex)) {
            (b'%', Some(h), Some(l)) => {
                out.push((h * 16 + l) as u8);
                i += 3;
            }
            (b, ..) => {
                out.push(b);
                i += 1;
            }
        }
    }
    String::from_utf8(out).ok().filter(|p| !p.chars().any(|c| c.is_control()))
}

/// Plazo para la primera respuesta del daemon.
const ANSWER_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(20);

/// Tope de una trama del daemon, más bajo que el del protocolo (64 MiB): la pantalla más
/// grande que se acepta (MAX_DIM × MAX_DIM) cabe de sobra, y una trama enorme se rechaza
/// antes de reservar su memoria y decodificarla (que multiplica su tamaño).
const MAX_MSG: usize = 16 << 20;

/// Lee un mensaje del daemon con el tope [`MAX_MSG`]. `None`: el daemon cerró.
async fn read_msg<R: AsyncRead + Unpin>(r: &mut R) -> std::io::Result<Option<ServerMsg>> {
    use tokio::io::AsyncReadExt;
    let mut header = [0u8; 4];
    match r.read_exact(&mut header).await {
        Ok(_) => {}
        Err(e) if e.kind() == std::io::ErrorKind::UnexpectedEof => return Ok(None),
        Err(e) => return Err(e),
    }
    let len = protocol::frame_len(header).map_err(std::io::Error::other)?;
    if len > MAX_MSG {
        return Err(std::io::Error::other(format!("el daemon mandó una trama demasiado grande ({} MiB)", len >> 20)));
    }
    let mut body = vec![0u8; len];
    r.read_exact(&mut body).await?;
    protocol::decode(&body).map(Some).map_err(std::io::Error::other)
}

/// Texto del servidor que acaba en un error o un aviso de la interfaz: como mucho [`MAX_TEXT`]
/// caracteres.
const MAX_TEXT: usize = 300;

pub fn clip(s: &str) -> String {
    let mut s = s.to_string();
    clip_in(&mut s);
    s
}

/// [`clip`] sobre el propio `String`, sin copiarlo si ya es corto.
fn clip_in(s: &mut String) {
    if let Some((i, _)) = s.char_indices().nth(MAX_TEXT) {
        s.truncate(i);
        s.push('…');
    }
}

/// Recorta lo que un programa del pane manda por OSC (título, cwd, notificación): no tiene
/// tope y un texto de megas se copiaría por JNI, se pintaría y se leería en voz alta entero.
/// El portapapeles tiene su propio tope en la app.
pub(crate) fn clip_event(event: &mut TermEvent) {
    match event {
        TermEvent::Title(t) | TermEvent::Cwd(t) => clip_in(t),
        TermEvent::Notification { title, body } => {
            if let Some(t) = title {
                clip_in(t);
            }
            clip_in(body);
        }
        _ => {}
    }
}

/// Lo mismo con los textos de los agentes: el detalle lo fija cualquier programa del pane
/// con `mterm agent-event`.
fn clip_agents(list: &mut [AgentInfo]) {
    for a in list {
        for s in [&mut a.session, &mut a.profile, &mut a.cwd, &mut a.project] {
            clip_in(s);
        }
        for s in [&mut a.detail, &mut a.worktree, &mut a.branch].into_iter().flatten() {
            clip_in(s);
        }
        a.transcripts.clear();
    }
}

/// Una respuesta que no toca: se nombra su tipo, sin volcar el contenido (que manda el
/// servidor y puede ocupar megas).
fn unexpected(m: &ServerMsg) -> anyhow::Error {
    let kind = match m {
        ServerMsg::Welcome { .. } => "Welcome",
        ServerMsg::Rejected { .. } => "Rejected",
        ServerMsg::Frame(_) => "Frame",
        ServerMsg::Event { .. } => "Event",
        ServerMsg::PaneExited { .. } => "PaneExited",
        ServerMsg::Layout(_) => "Layout",
        ServerMsg::Agents(_) => "Agents",
        ServerMsg::Sessions(_) => "Sessions",
        ServerMsg::Notice(_) => "Notice",
        ServerMsg::SessionEnded => "SessionEnded",
        ServerMsg::Features(_) => "Features",
        ServerMsg::PaneNav(_) => "PaneNav",
        _ => "otro",
    };
    anyhow::anyhow!("respuesta inesperada del daemon: {kind}")
}

async fn handshake<R, W>(reader: &mut R, writer: &mut W, hello: &ClientMsg) -> Result<ServerMsg>
where
    R: AsyncRead + Unpin,
    W: AsyncWrite + Unpin,
{
    use tokio::io::AsyncWriteExt;
    let exchange = async {
        protocol::io::write(writer, hello).await?;
        writer.flush().await?;
        read_msg(reader).await
    };
    // Si no se puede ni enviar, el canal ya está cerrado: mismo caso que no contestar.
    // Un daemon colgado (o un `.bashrc` que no deja arrancar `mterm proxy`) no deja la
    // pantalla esperando para siempre.
    let Ok(answer) = tokio::time::timeout(ANSWER_TIMEOUT, exchange).await else {
        bail!("el daemon de mterm no contestó en {} s", ANSWER_TIMEOUT.as_secs());
    };
    match answer {
        Ok(Some(ServerMsg::Rejected { reason })) => bail!("el daemon rechazó la conexión: {}", clip(&reason)),
        Ok(Some(msg)) => Ok(msg),
        // Sin respuesta: o no hay mterm en el servidor (el shell dice "command not
        // found" por stderr y cierra), o es un daemon de otra versión.
        Ok(None) | Err(_) => bail!(
            "no contestó ningún daemon de mterm: ¿está instalado en el servidor y es una versión que habla el protocolo {PROTOCOL_VERSION}?"
        ),
    }
}

/// Consulta de "primer mensaje": una petición, una respuesta, y se cierra.
async fn query<S>(stream: S, msg: ClientMsg) -> Result<ServerMsg>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let (r, mut w) = tokio::io::split(stream);
    let mut r = BufReader::new(r);
    handshake(&mut r, &mut w, &msg).await
}

pub async fn list_sessions<S: AsyncRead + AsyncWrite + Unpin>(stream: S) -> Result<Vec<SessionInfo>> {
    match query(stream, ClientMsg::ListSessions).await? {
        // Un nombre más largo que lo que se enseña no se puede ni mostrar ni abrir (recortado
        // sería otro nombre, y abrirlo crearía otra sesión): de un daemon roto o malicioso, fuera.
        ServerMsg::Sessions(mut s) => {
            s.retain(|x| x.name.chars().count() <= MAX_TEXT);
            Ok(s)
        }
        other => Err(unexpected(&other)),
    }
}

pub async fn list_agents<S: AsyncRead + AsyncWrite + Unpin>(stream: S) -> Result<Vec<AgentInfo>> {
    match query(stream, ClientMsg::ListAgents).await? {
        ServerMsg::Agents(mut a) => {
            clip_agents(&mut a);
            Ok(a)
        }
        other => Err(unexpected(&other)),
    }
}

/// Capacidades del daemon (`protocol::FEATURES`). Un daemon anterior a ellas
/// rechaza el mensaje: lista vacía.
pub async fn features<S: AsyncRead + AsyncWrite + Unpin>(stream: S) -> Result<Vec<String>> {
    let (r, mut w) = tokio::io::split(stream);
    let mut r = BufReader::new(r);
    use tokio::io::AsyncWriteExt;
    let exchange = async {
        protocol::io::write(&mut w, &ClientMsg::Features).await?;
        w.flush().await?;
        read_msg(&mut r).await
    };
    let Ok(answer) = tokio::time::timeout(ANSWER_TIMEOUT, exchange).await else {
        bail!("el daemon de mterm no contestó en {} s", ANSWER_TIMEOUT.as_secs());
    };
    match answer {
        Ok(Some(ServerMsg::Features(list))) => Ok(list),
        Ok(Some(ServerMsg::Rejected { .. })) => Ok(Vec::new()),
        Ok(Some(other)) => Err(unexpected(&other)),
        Ok(None) | Err(_) => bail!(
            "no contestó ningún daemon de mterm: ¿está instalado en el servidor y es una versión que habla el protocolo {PROTOCOL_VERSION}?"
        ),
    }
}

/// Recibe la lista de agentes al conectar y en cada cambio (`watch-agents`),
/// hasta que la conexión se cierre o nadie escuche. Lo que llega va por `out`;
/// al terminar se cierra el canal.
pub async fn watch_agents<S>(stream: S, out: mpsc::UnboundedSender<Vec<AgentInfo>>) -> Result<()>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let (r, mut w) = tokio::io::split(stream);
    let mut r = BufReader::new(r);
    let mut msg = handshake(&mut r, &mut w, &ClientMsg::WatchAgents).await?;
    loop {
        if let ServerMsg::Agents(mut list) = msg {
            clip_agents(&mut list);
            if out.send(list).is_err() {
                return Ok(());
            }
        }
        msg = match read_msg(&mut r).await? {
            Some(m) => m,
            None => return Ok(()),
        };
    }
}

/// Capacidades del daemon que usa [`attach`] (se preguntan antes con [`features`]).
#[derive(Debug, Clone, Copy, Default)]
pub struct Caps {
    /// Pedir un pane por pestaña mientras el móvil mande en el tamaño (`single-pane`).
    pub single_pane: bool,
    /// Con un pane por pestaña, pedir [`Update::PaneNav`]: cuántos hay y hacia dónde (`pane-nav`).
    pub pane_nav: bool,
    /// Se le puede preguntar el directorio del pane, [`Attached::pane_cwd`] (`pane-cwd`).
    pub pane_cwd: bool,
}

impl Caps {
    pub fn from_features(features: &[String]) -> Self {
        let has = |f: &str| features.iter().any(|x| x == f);
        Caps { single_pane: has(protocol::FEATURE_SINGLE_PANE), pane_nav: has(protocol::FEATURE_PANE_NAV), pane_cwd: has(protocol::FEATURE_PANE_CWD) }
    }
}

/// Se conecta a la sesión `session` (el daemon la crea si no existe) con el
/// tamaño de la pantalla del móvil, en celdas. Lanza las tareas de lectura y
/// escritura; lo que vaya pasando llega por `updates`.
///
/// `caps`: lo que este daemon sabe hacer de más ([`Caps`]).
pub async fn attach<S>(stream: S, session: &str, cols: u16, rows: u16, caps: Caps, updates: mpsc::UnboundedSender<Update>) -> Result<Attached>
where
    S: AsyncRead + AsyncWrite + Send + 'static,
{
    let (r, mut w) = tokio::io::split(stream);
    let mut r = BufReader::with_capacity(64 * 1024, r);
    let hello = ClientMsg::Hello { version: PROTOCOL_VERSION, client: "android".into(), session: session.into(), cols, rows, env: Vec::new() };
    let (host, session) = match handshake(&mut r, &mut w, &hello).await? {
        ServerMsg::Welcome { host, session, .. } => (clip(&host), clip(&session)),
        other => return Err(unexpected(&other)),
    };

    let (tx, mut rx) = mpsc::unbounded_channel::<ClientMsg>();
    if caps.single_pane {
        let _ = tx.send(ClientMsg::SinglePane(true));
        if caps.pane_nav {
            let _ = tx.send(ClientMsg::PaneNav(true));
        }
    }
    tokio::spawn(async move {
        use tokio::io::AsyncWriteExt;
        while let Some(msg) = rx.recv().await {
            let last = matches!(msg, ClientMsg::Detach);
            if protocol::io::write(&mut w, &msg).await.is_err() || w.flush().await.is_err() || last {
                break;
            }
        }
        let _ = w.shutdown().await;
    });

    let view = Arc::new(Mutex::new(View::default()));
    let shared = view.clone();
    let cwd_asks: Option<CwdAsks> = caps.pane_cwd.then(Default::default);
    let asks = cwd_asks.clone();
    tokio::spawn(async move {
        let end = loop {
            match read_msg(&mut r).await {
                // Respuesta a una pregunta de la app: no cambia nada que pintar.
                Ok(Some(ServerMsg::PaneCwd { cwd, .. })) => {
                    let waiting = asks.as_ref().and_then(|q| q.lock().unwrap().pop_front());
                    if let Some(tx) = waiting {
                        let _ = tx.send(cwd.filter(|d| d.starts_with('/') && d.len() <= MAX_PATH && !d.chars().any(|c| c.is_control())));
                    }
                }
                Ok(Some(msg)) => {
                    if let Some(u) = apply(&shared, msg) {
                        let ended = u == Update::SessionEnded;
                        if updates.send(u).is_err() {
                            return; // nadie escucha: la interfaz cerró esta conexión
                        }
                        if ended {
                            break None;
                        }
                    }
                }
                Ok(None) => break None,
                Err(e) => break Some(e.to_string()),
            }
        };
        let _ = updates.send(Update::Disconnected(end));
    });

    Ok(Attached { host, session, view, tx, cwd_asks })
}

/// Columnas o filas máximas de una pantalla que se acepta del daemon (de sobra para
/// cualquier terminal real).
const MAX_DIM: u16 = 1000;

/// Tope de réplicas y de celdas en total: sin él, un daemon malicioso podría
/// mandar tramas vacías de 1000×1000 para cientos de panes inventados (unos
/// 8 MB por trama de 47 bytes) hasta que Android matase la app.
const MAX_PANES: usize = 64;
const MAX_CELLS: usize = 4_000_000;
/// Lo mismo con las tablas de estilos, que se acumulan trama a trama: cada pane puede
/// llegar a 65536 (el id es u16), pero entre todos no más que esto (unos 5 MB). Un
/// daemon de verdad usa decenas o cientos por pane.
const MAX_STYLES: usize = 262_144;

fn cells(r: &Replica) -> usize {
    r.cols as usize * r.rows as usize
}

/// Hace sitio en el pane `pane` para `need` celdas y `styles` estilos: primero quita las
/// réplicas de panes que no están en el layout. `false` si aun así no cabe.
fn make_room(v: &mut View, pane: PaneId, need: usize, styles: usize) -> bool {
    let fits = |v: &View| {
        let others = v.panes.iter().filter(|(id, _)| **id != pane);
        let other_cells: usize = others.clone().map(|(_, r)| cells(r)).sum();
        let other_styles: usize = others.map(|(_, r)| r.styles.len()).sum();
        let count = v.panes.len() + usize::from(!v.panes.contains_key(&pane));
        other_cells + need <= MAX_CELLS && other_styles + styles <= MAX_STYLES && count <= MAX_PANES
    };
    if fits(v) {
        return true;
    }
    let layout = &v.layout;
    let visible: Vec<PaneId> = layout.panes.iter().map(|p| p.pane).collect();
    v.panes.retain(|id, _| *id == pane || visible.contains(id));
    fits(v)
}

/// Aplica un mensaje del daemon a la vista y dice qué cambió.
fn apply(view: &Mutex<View>, msg: ServerMsg) -> Option<Update> {
    let mut v = view.lock().unwrap();
    match msg {
        ServerMsg::Frame(mut f) => {
            // Un daemon roto o malicioso podría pedir una pantalla de 65535×65535,
            // decenas de GB que tumbarían la app al reservarlos: se ignora.
            // La tabla de estilos se acumula (styles_base + los nuevos): más allá de 65536 un
            // id u16 ya no puede usarlos, y sin tope un daemon malicioso la inflaría trama a
            // trama hasta cientos de MB con muy pocos bytes comprimidos.
            let styles = usize::from(f.styles_base) + f.new_styles.len();
            if f.cols > MAX_DIM || f.rows > MAX_DIM || styles > usize::from(u16::MAX) + 1 {
                return None;
            }
            // El tope de celdas cuenta cols×rows: las filas que traen más celdas que
            // `cols` (o caen fuera de `rows`) se recortan, que no lo burlen. Lo que
            // pasa de `cols` tampoco se pinta.
            let (cols, rows) = (usize::from(f.cols), f.rows);
            f.lines.retain(|(i, _)| *i < rows);
            for (_, line) in &mut f.lines {
                line.cells.truncate(cols);
            }
            // Los títulos los pone cualquier programa (OSC 0/2) y no tienen tope: uno de
            // megas se pintaría y leería en voz alta entero y viajaría en cada foto.
            if let Some(t) = &mut f.title {
                clip_in(t);
            }
            let pane = f.pane;
            let need = f.cols as usize * f.rows as usize;
            let current = v.panes.get(&pane).map(|r| (cells(r), r.styles.len()));
            if current.is_none_or(|(c, st)| need > c || styles > st) && !make_room(&mut v, pane, need, styles) {
                return None;
            }
            let rows = v.panes.entry(pane).or_default().apply_owned(*f);
            Some(Update::Screen { pane, rows })
        }
        ServerMsg::Layout(mut l) => {
            for tab in &mut l.tabs {
                clip_in(&mut tab.title);
            }
            // Las réplicas de los panes que salen del layout (otra pestaña, otro pane
            // en modo un pane) se conservan: el daemon recuerda qué estilos le mandó
            // a este cliente y al volver solo manda los nuevos. Sin la réplica, la
            // pantalla se quedaba sin colores. El tope de arriba limita lo que ocupan.
            v.layout = l.clone();
            Some(Update::Layout(l))
        }
        ServerMsg::Agents(mut a) => {
            clip_agents(&mut a);
            v.agents = a.clone();
            Some(Update::Agents(a))
        }
        ServerMsg::Event { pane, mut event } => {
            clip_event(&mut event);
            Some(Update::Event { pane, event })
        }
        ServerMsg::Notice(n) => Some(Update::Notice(clip(&n))),
        ServerMsg::PaneExited { pane, exit_code } => Some(Update::PaneExited { pane, exit_code }),
        ServerMsg::SessionEnded => Some(Update::SessionEnded),
        ServerMsg::PaneNav(n) => Some(Update::PaneNav(n)),
        // FocusRequest: notificación pulsada en *otro* cliente; Pong, Activity…: no son para nosotros.
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ruta_de_osc7() {
        assert_eq!(osc7_path("file://servidor/home/manu/mis%20cosas").as_deref(), Some("/home/manu/mis cosas"));
        assert_eq!(osc7_path("file:///srv/a%C3%B1o").as_deref(), Some("/srv/año"));
        assert_eq!(osc7_path("/tmp/suelta").as_deref(), Some("/tmp/suelta"));
        // Un `%` que no es de escape se queda como está.
        assert_eq!(osc7_path("file://h/tmp/100%").as_deref(), Some("/tmp/100%"));
        assert_eq!(osc7_path("file://solo-maquina"), None);
        assert_eq!(osc7_path("relativa"), None);
        assert_eq!(osc7_path("file://h/tmp/con%0Asalto"), None);
        assert_eq!(osc7_path("file://h/no%FFutf8"), None);
    }
    use protocol::{Frame, Line};
    use vt::{Cell, Cursor, Modes, MouseMode, Style};

    fn frame(pane: PaneId, text: &str) -> ServerMsg {
        let cells = text.chars().map(|ch| Cell { ch, ..Cell::default() }).collect();
        ServerMsg::Frame(Box::new(Frame {
            pane,
            full: true,
            cols: text.chars().count() as u16,
            rows: 1,
            styles_base: 0,
            new_styles: vec![Style::default()],
            lines: vec![(0, Line { cells, wrapped: false })],
            cursor: Cursor::default(),
            modes: Modes::CURSOR_VISIBLE,
            mouse: MouseMode::None,
            alt_screen: false,
            title: None,
            scroll_offset: 0,
            scrollback_len: 0,
            search_match: None,
            kitty_keyboard: 0,
        }))
    }

    #[tokio::test]
    async fn nombres_de_sesion_desmedidos_fuera() {
        let (client, server) = tokio::io::duplex(1 << 16);
        let fake = tokio::spawn(async move {
            let (r, mut w) = tokio::io::split(server);
            let mut r = BufReader::new(r);
            let _: ClientMsg = protocol::io::read(&mut r).await.unwrap().unwrap();
            let s = |name: String| SessionInfo { name, clients: 0, tabs: 1, panes: 1 };
            let list = vec![s("trabajo".into()), s("x".repeat(MAX_TEXT + 1)), s("y".repeat(MAX_TEXT))];
            protocol::io::write(&mut w, &ServerMsg::Sessions(list)).await.unwrap();
        });
        let got = list_sessions(client).await.unwrap();
        fake.await.unwrap();
        assert_eq!(got.iter().map(|x| x.name.chars().count()).collect::<Vec<_>>(), vec![7, MAX_TEXT]);
    }

    /// Un daemon de mentira al otro lado de un duplex: comprueba el `Hello`,
    /// manda pantalla, recibe teclas y termina la sesión.
    #[tokio::test]
    async fn attach_contra_un_daemon_falso() {
        let (client, server) = tokio::io::duplex(1 << 16);
        let fake = tokio::spawn(async move {
            let (r, mut w) = tokio::io::split(server);
            let mut r = BufReader::new(r);
            let hello: ClientMsg = protocol::io::read(&mut r).await.unwrap().unwrap();
            assert!(matches!(hello, ClientMsg::Hello { version: PROTOCOL_VERSION, cols: 40, rows: 10, ref session, .. } if session == "trabajo"));
            let welcome = ServerMsg::Welcome { version: PROTOCOL_VERSION, session: "trabajo".into(), pane: 1, host: "servidor".into() };
            protocol::io::write(&mut w, &welcome).await.unwrap();
            protocol::io::write(&mut w, &frame(1, "$ hola")).await.unwrap();
            let input: ClientMsg = protocol::io::read(&mut r).await.unwrap().unwrap();
            assert_eq!(input, ClientMsg::Input { pane: protocol::FOCUSED_PANE, data: b"ls\r".to_vec() });
            protocol::io::write(&mut w, &ServerMsg::SessionEnded).await.unwrap();
        });

        let (utx, mut urx) = mpsc::unbounded_channel();
        let a = attach(client, "trabajo", 40, 10, Caps::default(), utx).await.unwrap();
        assert_eq!((a.host.as_str(), a.session.as_str()), ("servidor", "trabajo"));
        assert_eq!(urx.recv().await, Some(Update::Screen { pane: 1, rows: vec![0] }));
        assert_eq!(a.view.lock().unwrap().panes[&1].text(), "$ hola");
        a.input(b"ls\r".to_vec());
        assert_eq!(urx.recv().await, Some(Update::SessionEnded));
        assert_eq!(urx.recv().await, Some(Update::Disconnected(None)));
        fake.await.unwrap();
    }

    /// Títulos y notificaciones los pone cualquier programa del pane (OSC) sin tope.
    #[test]
    fn titulos_y_notificaciones_enormes_se_recortan() {
        let view = Mutex::new(View::default());
        let big = "t".repeat(1 << 20);
        let ServerMsg::Frame(mut f) = frame(1, "x") else { unreachable!() };
        f.title = Some(big.clone());
        apply(&view, ServerMsg::Frame(f));
        assert_eq!(view.lock().unwrap().panes[&1].title.as_ref().unwrap().chars().count(), MAX_TEXT + 1);
        let ev = |event| match apply(&view, ServerMsg::Event { pane: 1, event }) {
            Some(Update::Event { event, .. }) => event,
            other => panic!("{other:?}"),
        };
        assert_eq!(ev(TermEvent::Title(big.clone())), TermEvent::Title(clip(&big)));
        let TermEvent::Notification { title, body } = ev(TermEvent::Notification { title: Some(big.clone()), body: big.clone() }) else { unreachable!() };
        assert!(title.unwrap().len() < 400 && body.len() < 400);
        // Lo corto pasa tal cual.
        assert_eq!(ev(TermEvent::Title("vim".into())), TermEvent::Title("vim".into()));
    }

    /// En modo shell no hay daemon de por medio: los eventos de vt pasan por el mismo recorte.
    #[test]
    fn el_titulo_enorme_del_shell_se_recorta() {
        let mut t = vt::Terminal::new(10, 2);
        t.feed(format!("\x1b]2;{}\x07\x1b]9;{}\x07", "t".repeat(1 << 20), "n".repeat(1 << 20)).as_bytes());
        let events = t.take_events();
        assert_eq!(events.len(), 2);
        for mut e in events {
            clip_event(&mut e);
            match e {
                TermEvent::Title(t) => assert_eq!(t.chars().count(), MAX_TEXT + 1),
                TermEvent::Notification { body, .. } => assert_eq!(body.chars().count(), MAX_TEXT + 1),
                other => panic!("{other:?}"),
            }
        }
        // Y la foto del shell tampoco copia el título entero.
        let snap = crate::screen::Snapshot::from_terminal(&crate::screen::Theme::default(), &t);
        assert_eq!(snap.title.unwrap().chars().count(), MAX_TEXT + 1);
    }

    #[test]
    fn los_textos_de_los_agentes_se_recortan() {
        let big = "d".repeat(1 << 20);
        let mut list = vec![AgentInfo {
            pane: 1,
            session: big.clone(),
            profile: "claude".into(),
            state: protocol::AgentState::NeedsInput,
            since_ms: 0,
            started_ms: 0,
            detail: Some(big.clone()),
            cwd: String::new(),
            project: big.clone(),
            worktree: None,
            branch: Some(big),
            turns: 0,
            work_ms: 0,
            transcripts: vec!["x".into(); 1000],
        }];
        clip_agents(&mut list);
        let a = &list[0];
        assert!([&a.session, a.detail.as_ref().unwrap(), &a.project, a.branch.as_ref().unwrap()].iter().all(|s| s.chars().count() == MAX_TEXT + 1));
        assert_eq!(a.profile, "claude");
        assert!(a.transcripts.is_empty());
    }

    #[test]
    fn pantalla_gigante_se_ignora() {
        let view = Mutex::new(View::default());
        let ServerMsg::Frame(mut f) = frame(1, "x") else { unreachable!() };
        f.full = false;
        f.cols = u16::MAX;
        f.rows = u16::MAX;
        assert_eq!(apply(&view, ServerMsg::Frame(f)), None);
        assert!(view.lock().unwrap().panes.is_empty());
        // Una normal sí entra.
        assert!(apply(&view, frame(1, "hola")).is_some());
    }

    #[test]
    fn muchos_panes_inventados_no_agotan_la_memoria() {
        let view = Mutex::new(View::default());
        for pane in 0..200 {
            let ServerMsg::Frame(mut f) = frame(pane, "") else { unreachable!() };
            f.cols = MAX_DIM;
            f.rows = MAX_DIM;
            apply(&view, ServerMsg::Frame(f));
        }
        let v = view.lock().unwrap();
        assert!(v.panes.len() <= MAX_PANES);
        assert!(v.panes.values().map(cells).sum::<usize>() <= MAX_CELLS);
    }

    #[test]
    fn las_tablas_de_estilos_no_burlan_el_tope() {
        // La prueba de concepto del revisor: tramas de 1×1 con styles_base = 65535 y
        // 65535 estilos nuevos, para 128 panes: sin tope, 8 millones de estilos (~190 MB).
        let view = Mutex::new(View::default());
        for pane in 0..128 {
            let ServerMsg::Frame(mut f) = frame(pane, "") else { unreachable!() };
            f.cols = 1;
            f.rows = 1;
            f.styles_base = u16::MAX;
            f.new_styles = vec![Style::default(); usize::from(u16::MAX)];
            apply(&view, ServerMsg::Frame(f));
        }
        // Y tramas que, cada una dentro del límite, llenan la tabla pane a pane.
        for pane in 200..300 {
            let ServerMsg::Frame(mut f) = frame(pane, "") else { unreachable!() };
            f.new_styles = vec![Style::default(); 60_000];
            apply(&view, ServerMsg::Frame(f));
        }
        let v = view.lock().unwrap();
        assert!(v.panes.values().all(|r| r.styles.len() <= usize::from(u16::MAX) + 1));
        assert!(v.panes.values().map(|r| r.styles.len()).sum::<usize>() <= MAX_STYLES);
        drop(v);
        // Una trama normal con sus estilos sigue entrando.
        let ServerMsg::Frame(mut f) = frame(1000, "hola") else { unreachable!() };
        f.new_styles = vec![Style::default(); 3];
        assert!(apply(&view, ServerMsg::Frame(f)).is_some());
    }

    #[test]
    fn filas_con_mas_celdas_que_columnas_no_burlan_el_tope() {
        let view = Mutex::new(View::default());
        let ServerMsg::Frame(mut f) = frame(1, "") else { unreachable!() };
        f.cols = 1;
        f.rows = 1;
        f.lines = vec![
            (0, Line { cells: vec![Cell::default(); 100_000], wrapped: false }),
            (7, Line { cells: vec![Cell::default(); 10], wrapped: false }),
        ];
        apply(&view, ServerMsg::Frame(f));
        let v = view.lock().unwrap();
        let r = &v.panes[&1];
        assert_eq!(r.lines.len(), 1);
        assert_eq!(r.lines[0].cells.len(), 1);
    }

    #[test]
    fn los_estilos_sobreviven_a_cambiar_de_pestana() {
        // Pane 1 con un estilo; un layout sin él (otra pestaña) y otro con él; luego
        // una trama incremental que solo trae los estilos nuevos (styles_base = 2):
        // el estilo 1 tiene que seguir ahí.
        let view = Mutex::new(View::default());
        let ServerMsg::Frame(mut f) = frame(1, "a") else { unreachable!() };
        let red = Style { fg: vt::Color::Indexed(1), ..Style::default() };
        f.new_styles.push(red);
        apply(&view, ServerMsg::Frame(f));
        let otra = Layout { panes: vec![], ..Layout::default() };
        apply(&view, ServerMsg::Layout(otra));
        let ServerMsg::Frame(mut f) = frame(1, "a") else { unreachable!() };
        f.full = false;
        f.lines.clear();
        f.styles_base = 2;
        f.new_styles.clear();
        apply(&view, ServerMsg::Frame(f));
        let v = view.lock().unwrap();
        assert_eq!(v.panes[&1].styles.get(1), Some(&red));
    }

    #[tokio::test(start_paused = true)]
    async fn un_daemon_que_no_contesta_no_cuelga() {
        // El otro lado acepta lo que se le manda pero nunca responde.
        let (client, _server) = tokio::io::duplex(1 << 16);
        let err = list_sessions(client).await.unwrap_err().to_string();
        assert!(err.contains("no contestó en"), "{err}");
        let (client, _server) = tokio::io::duplex(1 << 16);
        let err = features(client).await.unwrap_err().to_string();
        assert!(err.contains("no contestó en"), "{err}");
    }

    #[tokio::test]
    async fn una_trama_enorme_se_rechaza_por_la_cabecera() {
        // Solo la cabecera (20 MiB anunciados): se rechaza sin reservar ni esperar el cuerpo.
        let header = (20u32 << 20).to_be_bytes();
        let mut data: &[u8] = &header;
        let err = read_msg(&mut data).await.unwrap_err().to_string();
        assert!(err.contains("demasiado grande"), "{err}");
    }

    #[tokio::test]
    async fn una_respuesta_inesperada_enorme_no_se_vuelca_en_el_error() {
        let (client, server) = tokio::io::duplex(1 << 16);
        tokio::spawn(async move {
            let (r, mut w) = tokio::io::split(server);
            let mut r = BufReader::new(r);
            let _: ClientMsg = protocol::io::read(&mut r).await.unwrap().unwrap();
            protocol::io::write(&mut w, &ServerMsg::Notice("x".repeat(1 << 20))).await.unwrap();
        });
        let err = list_sessions(client).await.unwrap_err().to_string();
        assert_eq!(err, "respuesta inesperada del daemon: Notice");
        assert_eq!(clip(&"y".repeat(1 << 20)).chars().count(), MAX_TEXT + 1);
    }

    #[tokio::test]
    async fn sin_daemon_al_otro_lado() {
        // Lo que pasa cuando el servidor no tiene mterm: el canal se cierra sin contestar.
        let (client, server) = tokio::io::duplex(1024);
        drop(server);
        let err = list_sessions(client).await.unwrap_err().to_string();
        assert!(err.contains("no contestó ningún daemon"), "{err}");
    }

    #[tokio::test]
    async fn listar_sesiones() {
        let (client, server) = tokio::io::duplex(1 << 16);
        tokio::spawn(async move {
            let (r, mut w) = tokio::io::split(server);
            let mut r = BufReader::new(r);
            let msg: ClientMsg = protocol::io::read(&mut r).await.unwrap().unwrap();
            assert_eq!(msg, ClientMsg::ListSessions);
            let s = SessionInfo { name: "default".into(), clients: 1, tabs: 2, panes: 3 };
            protocol::io::write(&mut w, &ServerMsg::Sessions(vec![s])).await.unwrap();
        });
        let s = list_sessions(client).await.unwrap();
        assert_eq!((s.len(), s[0].name.as_str(), s[0].panes), (1, "default", 3));
    }
}
