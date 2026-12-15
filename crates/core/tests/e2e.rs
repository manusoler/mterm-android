//! De extremo a extremo por SSH de verdad: un servidor de russh dentro del
//! test (en 127.0.0.1, puerto efímero) que contesta a `mterm --version`, a
//! `mterm proxy` con un daemon de mentira y a `shell` con eco. Cubre lo que la
//! app hace contra un servidor: huella, autenticación, canales, protocolo y réplica.

use mterm_mobile_core::protocol::{AgentInfo, AgentState, ClientMsg, Frame, Layout, Line, PaneRect, ServerMsg, SessionInfo, TabInfo, PROTOCOL_VERSION};
use mterm_mobile_core::ssh::{Auth, ConnectError, HostKeyPolicy, HostKeyProblem, Remote, Server};
use mterm_mobile_core::{daemon, keys, shell, Update};
use russh::keys::{PrivateKey, PublicKey};
use russh::server::{self, Msg, Server as _, Session};
use russh::{Channel, ChannelId, ChannelMsg};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::BufReader;
use tokio::sync::mpsc;
use vt::{Cell, Cursor, Modes, MouseMode, Style};

#[derive(Clone)]
struct TestServer {
    allowed: PublicKey,
    channels: Arc<Mutex<HashMap<ChannelId, Channel<Msg>>>>,
    commands: Arc<Mutex<Vec<String>>>,
}

impl server::Server for TestServer {
    type Handler = Self;
    fn new_client(&mut self, _: Option<std::net::SocketAddr>) -> Self {
        self.clone()
    }
}

impl server::Handler for TestServer {
    type Error = russh::Error;

    async fn auth_publickey(&mut self, _user: &str, key: server::VerifiedPublicKey<'_>) -> Result<server::Auth, Self::Error> {
        // Solo los datos: el comentario de la clave no viaja por la red.
        Ok(if key.public_key.key_data() == self.allowed.key_data() { server::Auth::Accept } else { server::Auth::reject() })
    }

    async fn auth_password(&mut self, _user: &str, password: &str) -> Result<server::Auth, Self::Error> {
        Ok(if password == "secreto" { server::Auth::Accept } else { server::Auth::reject() })
    }

    async fn channel_open_session(&mut self, channel: Channel<Msg>, reply: server::ChannelOpenHandle, _: &mut Session) -> Result<(), Self::Error> {
        self.channels.lock().unwrap().insert(channel.id(), channel);
        reply.accept().await;
        Ok(())
    }

    async fn exec_request(&mut self, id: ChannelId, data: &[u8], session: &mut Session) -> Result<(), Self::Error> {
        session.channel_success(id)?;
        let cmd = String::from_utf8_lossy(data).into_owned();
        self.commands.lock().unwrap().push(cmd.clone());
        let Some(ch) = self.channels.lock().unwrap().remove(&id) else { return Ok(()) };
        if cmd.ends_with("mterm proxy") {
            tokio::spawn(fake_daemon(ch, self.commands.clone()));
        } else if cmd.starts_with("sh -c ") {
            tokio::spawn(run_for_real(ch, cmd));
        } else {
            tokio::spawn(async move {
                if cmd.contains("--version") {
                    let _ = ch.data_bytes(b"mterm 0.1.0\n".to_vec()).await;
                }
                let _ = ch.exit_status(0).await;
                let _ = ch.eof().await;
                let _ = ch.close().await;
            });
        }
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    async fn pty_request(&mut self, id: ChannelId, _: &str, _: u32, _: u32, _: u32, _: u32, _: &[(russh::Pty, u32)], session: &mut Session) -> Result<(), Self::Error> {
        session.channel_success(id)?;
        Ok(())
    }

    async fn shell_request(&mut self, id: ChannelId, session: &mut Session) -> Result<(), Self::Error> {
        session.channel_success(id)?;
        let Some(mut ch) = self.channels.lock().unwrap().remove(&id) else { return Ok(()) };
        tokio::spawn(async move {
            let _ = ch.data_bytes(b"\x1b[32m$\x1b[0m ".to_vec()).await;
            while let Some(msg) = ch.wait().await {
                if let ChannelMsg::Data { data } = msg {
                    let mut out = b"eco:".to_vec();
                    out.extend_from_slice(&data);
                    out.extend_from_slice(b"\r\n");
                    let _ = ch.data_bytes(out).await;
                }
            }
        });
        Ok(())
    }
}

/// Carpeta personal del «servidor» para las órdenes que se ejecutan de verdad.
fn home() -> PathBuf {
    std::env::temp_dir().join(format!("mterm-e2e-home-{}", std::process::id()))
}

/// Como sshd: la orden, a `sh -c`, con la entrada y las salidas del canal (para la subida
/// de ficheros, que es un script de shell y hay que verlo funcionar).
async fn run_for_real(mut ch: Channel<Msg>, cmd: String) {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    let mut child = tokio::process::Command::new("sh")
        .arg("-c")
        .arg(&cmd)
        .env("HOME", home())
        .current_dir(home())
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::piped())
        .spawn()
        .unwrap();
    let mut stdin = child.stdin.take();
    let mut stdout = child.stdout.take().unwrap();
    let mut stderr = child.stderr.take().unwrap();
    let (mut out, mut err) = ([0u8; 8192], Vec::new());
    let mut out_open = true;
    loop {
        tokio::select! {
            msg = ch.wait() => match msg {
                Some(ChannelMsg::Data { data }) => {
                    if let Some(i) = stdin.as_mut() {
                        let _ = i.write_all(&data).await;
                    }
                }
                Some(ChannelMsg::Eof) => stdin = None,
                // El cliente cerró el canal (subida cancelada): fuera el proceso.
                None => {
                    let _ = child.kill().await;
                    return;
                }
                _ => {}
            },
            n = stdout.read(&mut out), if out_open => match n {
                Ok(n) if n > 0 => {
                    let _ = ch.data_bytes(out[..n].to_vec()).await;
                }
                _ => out_open = false,
            },
            status = child.wait(), if !out_open => {
                let _ = stderr.read_to_end(&mut err).await;
                if !err.is_empty() {
                    let _ = ch.extended_data_bytes(1, std::mem::take(&mut err)).await;
                }
                let _ = ch.exit_status(status.ok().and_then(|s| s.code()).unwrap_or(255) as u32).await;
                let _ = ch.eof().await;
                let _ = ch.close().await;
                return;
            }
        }
    }
}

fn frame(text: &str) -> ServerMsg {
    let cells = text.chars().map(|ch| Cell { ch, ..Cell::default() }).collect();
    ServerMsg::Frame(Box::new(Frame {
        pane: 1,
        full: true,
        cols: 20,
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

/// Lo justo de mtermd: sesiones, y una sesión que repite lo que se teclea.
async fn fake_daemon(ch: Channel<Msg>, log: Arc<Mutex<Vec<String>>>) {
    let (r, mut w) = tokio::io::split(ch.into_stream());
    let mut r = BufReader::new(r);
    match protocol::io::read::<ClientMsg, _>(&mut r).await {
        Ok(Some(ClientMsg::Features)) => {
            let list = vec!["single-pane".to_string(), "watch-agents".to_string()];
            let _ = protocol::io::write(&mut w, &ServerMsg::Features(list)).await;
        }
        Ok(Some(ClientMsg::WatchAgents)) => {
            let _ = protocol::io::write(&mut w, &ServerMsg::Agents(vec![])).await;
            tokio::time::sleep(Duration::from_millis(20)).await;
            let a = AgentInfo {
                pane: 7, session: "trabajo".into(), profile: "claude".into(), state: AgentState::NeedsInput,
                since_ms: 0, started_ms: 0, detail: None, cwd: "/".into(), project: "/".into(),
                worktree: None, branch: None, turns: 0, work_ms: 0, transcripts: vec![],
            };
            let _ = protocol::io::write(&mut w, &ServerMsg::Agents(vec![a])).await;
        }
        Ok(Some(ClientMsg::ListSessions)) => {
            let s = SessionInfo { name: "trabajo".into(), clients: 1, tabs: 2, panes: 3 };
            let _ = protocol::io::write(&mut w, &ServerMsg::Sessions(vec![s])).await;
        }
        Ok(Some(ClientMsg::Hello { session, .. })) => {
            let welcome = ServerMsg::Welcome { version: PROTOCOL_VERSION, session, pane: 1, host: "servidor-de-prueba".into() };
            let layout = Layout { cols: 20, rows: 1, tabs: vec![TabInfo { id: 1, title: "uno".into(), active: true, agent: None }], panes: vec![PaneRect { pane: 1, x: 0, y: 0, w: 20, h: 1 }], focus: 1, zoomed: false };
            let _ = protocol::io::write(&mut w, &welcome).await;
            let _ = protocol::io::write(&mut w, &ServerMsg::Layout(layout)).await;
            let _ = protocol::io::write(&mut w, &frame("$ ")).await;
            while let Ok(Some(msg)) = protocol::io::read::<ClientMsg, _>(&mut r).await {
                match msg {
                    ClientMsg::Input { data, .. } => {
                        let _ = protocol::io::write(&mut w, &frame(&format!("$ {}", String::from_utf8_lossy(&data).trim()))).await;
                    }
                    ClientMsg::SinglePane(on) => log.lock().unwrap().push(format!("single-pane {on}")),
                    ClientMsg::PaneNav(on) => log.lock().unwrap().push(format!("pane-nav {on}")),
                    ClientMsg::PaneCwd => {
                        let _ = protocol::io::write(&mut w, &ServerMsg::PaneCwd { pane: 1, cwd: Some("/srv/proyecto".into()) }).await;
                    }
                    ClientMsg::Detach => break,
                    _ => {}
                }
            }
        }
        _ => {}
    }
    use tokio::io::AsyncWriteExt;
    let _ = w.shutdown().await;
}

async fn start(allowed: PublicKey) -> (u16, Arc<Mutex<Vec<String>>>) {
    let config = Arc::new(server::Config {
        keys: vec![PrivateKey::random(&mut rand::rng(), russh::keys::Algorithm::Ed25519).unwrap()],
        auth_rejection_time: Duration::from_millis(10),
        auth_rejection_time_initial: Some(Duration::from_millis(0)),
        ..Default::default()
    });
    let listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let commands = Arc::new(Mutex::new(Vec::new()));
    let mut srv = TestServer { allowed, channels: Default::default(), commands: commands.clone() };
    tokio::spawn(async move {
        let _ = srv.run_on_socket(config, &listener).await;
    });
    (port, commands)
}

fn known_hosts(name: &str) -> PathBuf {
    let p = std::env::temp_dir().join(format!("mterm-e2e-{}-{name}", std::process::id()));
    let _ = std::fs::remove_file(&p);
    p
}

async fn next_screen(rx: &mut mpsc::UnboundedReceiver<Update>) {
    loop {
        match tokio::time::timeout(Duration::from_secs(5), rx.recv()).await.expect("sin noticias del servidor") {
            Some(Update::Screen { .. }) => return,
            Some(_) => {}
            None => panic!("canal cerrado"),
        }
    }
}

#[tokio::test]
async fn ssh_huella_daemon_y_shell() {
    let key = Arc::new(keys::generate("prueba@movil").unwrap());
    let (port, commands) = start(key.public_key().clone()).await;
    let server = Server { host: "127.0.0.1".into(), port, user: "manu".into() };
    let kh = known_hosts("ok");
    let policy = |accept: Option<String>| HostKeyPolicy { known_hosts: kh.clone(), accept };

    // Servidor desconocido: no se conecta y da la huella para preguntar.
    let fp = match Remote::connect(&server, Auth::Key(key.clone()), policy(None)).await {
        Err(ConnectError::HostKey(HostKeyProblem::Unknown { fingerprint, .. })) => fingerprint,
        other => panic!("se esperaba servidor desconocido, no {:?}", other.err()),
    };
    assert!(fp.starts_with("SHA256:"));
    // Aceptada: conecta y la recuerda; la próxima vez ya no pregunta.
    Remote::connect(&server, Auth::Key(key.clone()), policy(Some(fp.clone()))).await.unwrap().close().await;
    // (russh deja una línea en blanco delante al crear el fichero.)
    assert!(std::fs::read_to_string(&kh).unwrap().trim_start().starts_with(&format!("[127.0.0.1]:{port} ssh-ed25519 ")));
    let remote = Remote::connect(&server, Auth::Key(key.clone()), policy(None)).await.unwrap();

    assert_eq!(remote.mterm_version().await.unwrap().as_deref(), Some("mterm 0.1.0"));

    let sessions = daemon::list_sessions(remote.proxy().await.unwrap()).await.unwrap();
    assert_eq!((sessions[0].name.as_str(), sessions[0].panes), ("trabajo", 3));

    // Attach: pantalla inicial, teclas, y la pantalla responde.
    let (tx, mut rx) = mpsc::unbounded_channel();
    let a = daemon::attach(remote.proxy().await.unwrap(), "trabajo", 20, 1, daemon::Caps { single_pane: true, pane_nav: true, pane_cwd: true }, tx).await.unwrap();
    assert_eq!(a.host, "servidor-de-prueba");
    next_screen(&mut rx).await;
    a.input(b"ls\r".to_vec());
    next_screen(&mut rx).await;
    assert_eq!(a.view.lock().unwrap().panes[&1].text(), "$ ls");
    assert_eq!(a.view.lock().unwrap().layout.tabs[0].title, "uno");
    // Dónde está el pane (para proponer el destino de una subida).
    assert_eq!(a.pane_cwd().await.as_deref(), Some("/srv/proyecto"));
    a.detach();
    assert!(commands.lock().unwrap().iter().any(|c| c == "single-pane true"));
    assert!(commands.lock().unwrap().iter().any(|c| c == "pane-nav true"));

    // Capacidades y agentes en directo.
    let features = daemon::features(remote.proxy().await.unwrap()).await.unwrap();
    assert_eq!(features, ["single-pane", "watch-agents"]);
    let (tx, mut rx) = mpsc::unbounded_channel();
    let stream = remote.proxy().await.unwrap();
    tokio::spawn(async move { daemon::watch_agents(stream, tx).await });
    assert!(rx.recv().await.unwrap().is_empty());
    let list = rx.recv().await.unwrap();
    assert_eq!((list[0].pane, list[0].state), (7, AgentState::NeedsInput));
    assert!(rx.recv().await.is_none(), "se cierra con la conexión");

    // Shell normal: el eco pasa por la emulación VT del móvil.
    let (tx, mut rx) = mpsc::unbounded_channel();
    let sh = shell::open(&remote, 30, 4, tx).await.unwrap();
    next_screen(&mut rx).await;
    sh.input(b"hola".to_vec());
    next_screen(&mut rx).await;
    let text = mterm_mobile_core::screen::Snapshot::from_terminal(&Default::default(), &sh.term.lock().unwrap()).text();
    assert_eq!(text, "$ eco:hola");

    remote.install_key("ssh-ed25519 AAAA prueba").await.unwrap();
    assert!(commands.lock().unwrap().iter().any(|c| c.contains("authorized_keys") && c.contains("ssh-ed25519 AAAA prueba")));
    // Un apóstrofo en el comentario va entre comillas; un salto de línea se rechaza antes de mandar nada.
    remote.install_key("ssh-ed25519 AAAA manu's portátil").await.unwrap();
    assert!(commands.lock().unwrap().iter().any(|c| c.contains(r"'ssh-ed25519 AAAA manu'\''s portátil'")));
    assert!(remote.install_key("ssh-ed25519 AAAA\nx").await.is_err());
    remote.close().await;
}

#[tokio::test]
async fn autenticacion_y_clave_cambiada() {
    let key = Arc::new(keys::generate("bueno").unwrap());
    let (port, _) = start(key.public_key().clone()).await;
    let server = Server { host: "127.0.0.1".into(), port, user: "manu".into() };
    let kh = known_hosts("auth");
    let fp = match Remote::connect(&server, Auth::Key(key.clone()), HostKeyPolicy { known_hosts: kh.clone(), accept: None }).await {
        Err(ConnectError::HostKey(HostKeyProblem::Unknown { fingerprint, .. })) => fingerprint,
        _ => panic!(),
    };
    let ok = |accept: Option<String>| HostKeyPolicy { known_hosts: kh.clone(), accept };

    // La clave buena entra; otra, no. La contraseña buena entra; la mala, no.
    assert!(Remote::connect(&server, Auth::Key(key.clone()), ok(Some(fp.clone()))).await.is_ok());
    let otra = Arc::new(keys::generate("malo").unwrap());
    assert!(matches!(Remote::connect(&server, Auth::Key(otra), ok(Some(fp.clone()))).await, Err(ConnectError::AuthRejected)));
    assert!(Remote::connect(&server, Auth::Password("secreto".into()), ok(None)).await.is_ok());
    assert!(matches!(Remote::connect(&server, Auth::Password("nop".into()), ok(None)).await, Err(ConnectError::AuthRejected)));

    // El known_hosts dice otra clave para este servidor: bloqueo, aunque se "acepte".
    let falsa = keys::generate("x").unwrap().public_key().to_openssh().unwrap();
    std::fs::write(&kh, format!("[127.0.0.1]:{port} {falsa}\n")).unwrap();
    match Remote::connect(&server, Auth::Key(key.clone()), ok(Some(fp.clone()))).await {
        Err(ConnectError::HostKey(HostKeyProblem::Changed { fingerprint, .. })) => assert_eq!(fingerprint, fp),
        other => panic!("se esperaba clave cambiada, no {:?}", other.err()),
    }
}

#[tokio::test]
async fn subir_un_fichero() {
    use mterm_mobile_core::ssh::UploadError;
    let key = Arc::new(keys::generate("prueba@movil").unwrap());
    let (port, _) = start(key.public_key().clone()).await;
    let server = Server { host: "127.0.0.1".into(), port, user: "manu".into() };
    let kh = known_hosts("subir");
    let fp = match Remote::connect(&server, Auth::Key(key.clone()), HostKeyPolicy { known_hosts: kh.clone(), accept: None }).await {
        Err(ConnectError::HostKey(HostKeyProblem::Unknown { fingerprint, .. })) => fingerprint,
        _ => panic!("debería pedir la huella"),
    };
    let remote = Remote::connect(&server, Auth::Key(key), HostKeyPolicy { known_hosts: kh, accept: Some(fp) }).await.unwrap();

    // Carpeta y nombre con espacios y un apóstrofo: todo va entre comillas de shell.
    let home = home();
    let dir = home.join("mis cosas");
    let _ = std::fs::remove_dir_all(&home);
    std::fs::create_dir_all(&dir).unwrap();
    let dir = dir.canonicalize().unwrap();
    let name = "informe de l'año.bin";
    let dest = dir.join(name);
    let content: Vec<u8> = (0..300_000u32).map(|i| (i % 251) as u8).collect();
    let parts = || std::fs::read_dir(&dir).unwrap().filter_map(|e| e.ok()).filter(|e| e.file_name().to_string_lossy().ends_with(".part")).count();

    let mut up = remote.upload_start("~/mis cosas", name, false).await.unwrap();
    assert_eq!(up.path(), dest.to_str().unwrap());
    for chunk in content.chunks(64 * 1024) {
        up.write(chunk).await.unwrap();
    }
    assert_eq!(up.sent(), content.len() as u64);
    // Hasta que acaba no existe con su nombre: solo el provisional.
    assert!(!dest.exists());
    assert_eq!(parts(), 1);
    assert_eq!(up.finish().await.unwrap(), dest.to_str().unwrap());
    assert!(std::fs::read(&dest).unwrap() == content, "contenido distinto");
    assert_eq!(parts(), 0);

    // Ya existe: no se pisa sin permiso, y el que había sigue entero.
    match remote.upload_start(dir.to_str().unwrap(), name, false).await {
        Err(UploadError::Exists(n)) => assert_eq!(n, name),
        other => panic!("debería avisar de que existe: {:?}", other.map(|u| u.path().to_string())),
    }
    assert!(std::fs::read(&dest).unwrap() == content);
    assert_eq!(parts(), 0);
    let mut up = remote.upload_start(dir.to_str().unwrap(), name, true).await.unwrap();
    up.write(b"nuevo").await.unwrap();
    up.finish().await.unwrap();
    assert_eq!(std::fs::read(&dest).unwrap(), b"nuevo");

    // Cancelar no deja nada.
    let mut up = remote.upload_start("mis cosas", "a medias.txt", false).await.unwrap();
    up.write(b"medio fichero").await.unwrap();
    up.abort().await;
    assert!(!dir.join("a medias.txt").exists());
    assert_eq!(parts(), 0);

    // Un fichero vacío también se sube.
    let up = remote.upload_start("", "vacío", false).await.unwrap();
    let path = up.finish().await.unwrap();
    assert_eq!(std::fs::read(&path).unwrap(), b"");

    // El nombre no puede salirse de la carpeta.
    let up = remote.upload_start("~/mis cosas", "../../fuera.txt", false).await.unwrap();
    assert_eq!(up.path(), dir.join("fuera.txt").to_str().unwrap());
    up.abort().await;

    for (d, n, text) in [("~/no existe", "x", "no existe"), ("~", "mis cosas", "es una carpeta"), ("/proc", "x", "no se puede escribir")] {
        match remote.upload_start(d, n, false).await {
            Err(UploadError::Other(e)) => assert!(e.to_string().contains(text), "{e}"),
            other => panic!("{d}/{n} debería fallar: {:?}", other.map(|u| u.path().to_string())),
        }
    }
    let _ = std::fs::remove_dir_all(&home);
}
