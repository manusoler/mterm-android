//! Conexión SSH con russh: sin el binario `ssh`, que en Android no hay.
//!
//! Una sola conexión por servidor; cada cosa va por su canal: un `mterm proxy`
//! por sesión conectada, otro para cada consulta (`ListSessions`…), un shell…
//! El protocolo de mterm hace una petición "de primer mensaje" por conexión al
//! daemon, y abrir un canal sobre una conexión ya hecha cuesta un viaje de ida y
//! vuelta, no un handshake nuevo.

use anyhow::{Context, Result, anyhow, bail};
use russh::client::{self, Handle};
use russh::keys::{HashAlg, PrivateKey, PrivateKeyWithHashAlg, PublicKey, PublicKeyOrCertificate};
use russh::{ChannelMsg, Disconnect};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

/// Un servidor, tal y como lo guarda la app.
#[derive(Debug, Clone, PartialEq)]
pub struct Server {
    pub host: String,
    pub port: u16,
    pub user: String,
}

pub enum Auth {
    Key(Arc<PrivateKey>),
    /// Solo para el primer contacto (instalar la clave del dispositivo).
    Password(String),
}

/// Por qué no nos fiamos de la clave del servidor.
#[derive(Debug, Clone, PartialEq)]
pub enum HostKeyProblem {
    /// Primera vez que lo vemos: hay que preguntar al usuario y, si acepta,
    /// reintentar con `accept = Some(fingerprint)`.
    Unknown { fingerprint: String, key_type: &'static str },
    /// La clave no es la de siempre. Puede ser una reinstalación… o un ataque:
    /// no se ofrece aceptarla sin más.
    Changed { fingerprint: String, key_type: &'static str },
}

#[derive(Debug)]
pub enum ConnectError {
    HostKey(HostKeyProblem),
    /// El servidor no aceptó la clave/contraseña.
    AuthRejected,
    Other(anyhow::Error),
}

impl std::fmt::Display for ConnectError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ConnectError::HostKey(HostKeyProblem::Unknown { fingerprint, key_type }) => write!(f, "servidor desconocido ({key_type} {fingerprint})"),
            ConnectError::HostKey(HostKeyProblem::Changed { fingerprint, key_type }) => write!(f, "¡la clave del servidor ha cambiado! ({key_type} {fingerprint})"),
            ConnectError::AuthRejected => write!(f, "el servidor rechazó la autenticación"),
            ConnectError::Other(e) => write!(f, "{e:#}"),
        }
    }
}
impl std::error::Error for ConnectError {}

impl From<anyhow::Error> for ConnectError {
    fn from(e: anyhow::Error) -> Self {
        ConnectError::Other(e)
    }
}

/// Qué hacer con la clave del servidor.
pub struct HostKeyPolicy {
    /// `known_hosts` propio de la app (formato OpenSSH).
    pub known_hosts: PathBuf,
    /// Huella que el usuario ya aceptó para un servidor nuevo.
    pub accept: Option<String>,
}

/// Algoritmos de clave de host que se aceptan: los de russh menos `ssh-rsa` (firma con SHA-1,
/// que OpenSSH desactivó en la 8.8). Con RSA se sigue aceptando rsa-sha2-256/512.
fn host_key_algorithms() -> Vec<russh::keys::Algorithm> {
    russh::Preferred::DEFAULT.key.iter().filter(|a| !matches!(a, russh::keys::Algorithm::Rsa { hash: None })).cloned().collect()
}

pub fn fingerprint(key: &PublicKey) -> String {
    key.fingerprint(HashAlg::Sha256).to_string()
}

/// El tipo de la clave como en el nombre de su fichero en el servidor
/// (`/etc/ssh/ssh_host_<tipo>_key.pub`), para comprobar la huella contra el que toca.
pub fn host_key_type(key: &PublicKey) -> &'static str {
    use russh::keys::Algorithm;
    match key.algorithm() {
        Algorithm::Ed25519 | Algorithm::SkEd25519 => "ed25519",
        Algorithm::Ecdsa { .. } | Algorithm::SkEcdsaSha2NistP256 => "ecdsa",
        Algorithm::Rsa { .. } => "rsa",
        Algorithm::Dsa => "dsa",
        _ => "desconocido",
    }
}

/// Qué hacer con la clave que presenta el servidor: `None` si es de fiar (ya
/// conocida, o la que el usuario acaba de aceptar, que se guarda).
fn host_key_verdict(host: &str, port: u16, key: &PublicKey, policy: &HostKeyPolicy) -> Result<Option<HostKeyProblem>, russh::keys::Error> {
    let fp = fingerprint(key);
    let key_type = host_key_type(key);
    Ok(match russh::keys::check_known_hosts_path(host, port, key, &policy.known_hosts) {
        Ok(true) => None,
        // russh solo avisa del cambio si la clave guardada es del mismo tipo. Si
        // el servidor ya se conocía con claves de otro tipo, también es un cambio:
        // si no, quien se ponga en medio ofreciendo otro algoritmo pasaría por un
        // servidor nuevo que se acepta con un toque.
        Ok(false) if !russh::keys::known_hosts::known_host_keys_path(host, port, &policy.known_hosts)?.is_empty() => {
            Some(HostKeyProblem::Changed { fingerprint: fp, key_type })
        }
        Ok(false) if policy.accept.as_deref() == Some(fp.as_str()) => {
            if let Some(dir) = policy.known_hosts.parent() {
                let _ = std::fs::create_dir_all(dir);
            }
            russh::keys::known_hosts::learn_known_hosts_path(host, port, key, &policy.known_hosts)?;
            None
        }
        Ok(false) => Some(HostKeyProblem::Unknown { fingerprint: fp, key_type }),
        Err(russh::keys::Error::KeyChanged { .. }) => Some(HostKeyProblem::Changed { fingerprint: fp, key_type }),
        Err(e) => return Err(e),
    })
}

struct Client {
    host: String,
    port: u16,
    policy: HostKeyPolicy,
    problem: Arc<Mutex<Option<HostKeyProblem>>>,
}

impl client::Handler for Client {
    type Error = russh::Error;

    async fn check_server_key(&mut self, key: &PublicKeyOrCertificate) -> Result<bool, Self::Error> {
        let PublicKeyOrCertificate::PublicKey { key, .. } = key else {
            // Certificados de host: sin CA configurada no hay con qué validarlos.
            return Ok(false);
        };
        let verdict = host_key_verdict(&self.host, self.port, key, &self.policy)?;
        let ok = verdict.is_none();
        *self.problem.lock().unwrap() = verdict;
        Ok(ok)
    }
}

/// Una conexión SSH abierta con un servidor.
#[derive(Clone)]
pub struct Remote {
    handle: Arc<Handle<Client>>,
    pub server: Server,
}

/// ¿Está la app a la vista? Con ella a la vista se comprueba la conexión cada
/// [`FAST_KEEPALIVE`]; si no (solo vigila el servicio de avisos), cada [`SLOW_KEEPALIVE`].
static FOREGROUND: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

pub fn set_foreground(fg: bool) {
    FOREGROUND.store(fg, std::sync::atomic::Ordering::Relaxed);
}

/// Con la app a la vista: enterarse pronto de que la conexión murió (el móvil cambia de
/// red y se duerme) y reconectar, mejor que quedarse colgado.
const FAST_KEEPALIVE: Duration = Duration::from_secs(15);
/// En segundo plano: cada keepalive despierta la radio del móvil, y con 15 s apenas
/// llegaba a dormir. 60 s aguanta los NAT de casi todas las operadoras; los cambios de
/// red ya los ve la app y reabre la conexión.
const SLOW_KEEPALIVE: Duration = Duration::from_secs(60);

/// Ping cada [`FAST_KEEPALIVE`] mientras la app esté a la vista; tres sin respuesta
/// cierran la conexión. El keepalive de russh ([`SLOW_KEEPALIVE`]) sigue debajo siempre.
fn spawn_fast_keepalive(handle: std::sync::Weak<Handle<Client>>) {
    tokio::spawn(async move {
        let mut misses = 0;
        loop {
            tokio::time::sleep(FAST_KEEPALIVE).await;
            let Some(h) = handle.upgrade() else { break };
            if h.is_closed() {
                break;
            }
            if !FOREGROUND.load(std::sync::atomic::Ordering::Relaxed) {
                misses = 0;
                continue;
            }
            match tokio::time::timeout(FAST_KEEPALIVE, h.send_ping()).await {
                Ok(Ok(())) => misses = 0,
                _ => {
                    misses += 1;
                    if misses >= 3 {
                        let _ = h.disconnect(Disconnect::ByApplication, "", "es").await;
                        break;
                    }
                }
            }
        }
    });
}

/// Lo que devuelve un comando ejecutado en el servidor.
#[derive(Debug)]
pub struct Output {
    pub status: Option<u32>,
    pub stdout: Vec<u8>,
    pub stderr: Vec<u8>,
}

impl Remote {
    pub async fn connect(server: &Server, auth: Auth, policy: HostKeyPolicy) -> Result<Remote, ConnectError> {
        let config = Arc::new(client::Config {
            // El de fondo, largo; con la app a la vista, además, spawn_fast_keepalive.
            keepalive_interval: Some(SLOW_KEEPALIVE),
            keepalive_max: 3,
            // Comprimir si el servidor deja (OpenSSH ofrece zlib@openssh.com, que
            // empieza tras autenticarse): la salida de una terminal baja 6-7 veces
            // menos datos, y en red móvil eso se nota.
            preferred: russh::Preferred {
                compression: std::borrow::Cow::Borrowed(&[
                    russh::compression::ZLIB_LEGACY,
                    russh::compression::ZLIB,
                    russh::compression::NONE,
                ]),
                key: std::borrow::Cow::Owned(host_key_algorithms()),
                ..Default::default()
            },
            ..Default::default()
        });
        let problem = Arc::new(Mutex::new(None));
        let handler = Client { host: server.host.clone(), port: server.port, policy, problem: problem.clone() };
        let addr = (server.host.as_str(), server.port);
        let connecting = client::connect(config, addr, handler);
        let mut handle = match tokio::time::timeout(Duration::from_secs(15), connecting).await {
            Err(_) => return Err(anyhow!("{}:{} no contesta", server.host, server.port).into()),
            Ok(Ok(h)) => h,
            Ok(Err(e)) => {
                if let Some(p) = problem.lock().unwrap().take() {
                    return Err(ConnectError::HostKey(p));
                }
                if let russh::Error::NoCommonAlgo { kind: russh::AlgorithmKind::Key, theirs, .. } = &e
                    && theirs.iter().any(|a| a == "ssh-rsa")
                {
                    return Err(anyhow!(
                        "{}:{} solo ofrece claves de host ssh-rsa con SHA-1, que ya no se aceptan: actualiza su OpenSSH (7.2 o más)",
                        server.host,
                        server.port
                    )
                    .into());
                }
                return Err(anyhow::Error::from(e).context(format!("conectar con {}:{}", server.host, server.port)).into());
            }
        };
        let ok = match auth {
            Auth::Key(key) => {
                let hash = handle.best_supported_rsa_hash().await.context("negociar el hash RSA")?.flatten();
                handle.authenticate_publickey(&server.user, PrivateKeyWithHashAlg::new(key, hash)).await.context("autenticar con la clave")?.success()
            }
            Auth::Password(pw) => handle.authenticate_password(&server.user, pw).await.context("autenticar con contraseña")?.success(),
        };
        if !ok {
            return Err(ConnectError::AuthRejected);
        }
        let handle = Arc::new(handle);
        spawn_fast_keepalive(Arc::downgrade(&handle));
        Ok(Remote { handle, server: server.clone() })
    }

    pub fn is_closed(&self) -> bool {
        self.handle.is_closed()
    }

    /// Ejecuta un comando sin terminal y recoge su salida. Con plazo ([`EXEC_TIMEOUT`])
    /// y tope de salida ([`EXEC_MAX_OUTPUT`]): un servidor que no contesta o que vuelca
    /// sin fin (un `.bashrc` ruidoso, uno malicioso) no cuelga ni agota la app.
    pub async fn exec(&self, command: &str) -> Result<Output> {
        let mut ch = self.handle.channel_open_session().await.context("abrir canal")?;
        let run = async {
            ch.exec(true, command).await.context("ejecutar")?;
            let mut out = Output { status: None, stdout: Vec::new(), stderr: Vec::new() };
            while let Some(msg) = ch.wait().await {
                match msg {
                    ChannelMsg::Data { data } => out.stdout.extend_from_slice(&data),
                    ChannelMsg::ExtendedData { data, ext: 1 } => out.stderr.extend_from_slice(&data),
                    ChannelMsg::ExitStatus { exit_status } => out.status = Some(exit_status),
                    _ => {}
                }
                if out.stdout.len() + out.stderr.len() > EXEC_MAX_OUTPUT {
                    bail!("el servidor devolvió más de {} KB al ejecutar una orden", EXEC_MAX_OUTPUT / 1024);
                }
            }
            Ok(out)
        };
        let res = tokio::time::timeout(EXEC_TIMEOUT, run).await;
        if !matches!(res, Ok(Ok(_))) {
            let _ = ch.close().await;
        }
        res.map_err(|_| anyhow!("el servidor no contestó en {} s", EXEC_TIMEOUT.as_secs()))?
    }

    /// Canal con el protocolo de mterm: `mterm proxy` en el servidor puentea
    /// su stdio con el socket del daemon (y lo arranca si no está).
    pub async fn proxy(&self) -> Result<russh::ChannelStream<client::Msg>> {
        let ch = self.handle.channel_open_session().await.context("abrir canal")?;
        // Un shell no interactivo no lee el `.profile`: si mterm está en
        // ~/.local/bin (donde lo deja install.sh) no estaría en el PATH.
        ch.exec(true, format!("PATH=\"$HOME/.local/bin:$PATH\" exec {}", MTERM)).await.context("ejecutar mterm proxy")?;
        Ok(ch.into_stream())
    }

    /// Canal de sesión para un shell interactivo (ver [`crate::shell`]).
    pub(crate) async fn session_channel(&self) -> Result<russh::Channel<client::Msg>> {
        self.handle.channel_open_session().await.context("abrir canal")
    }

    /// ¿Hay mterm en el servidor? Su versión (`mterm --version`), si la hay.
    pub async fn mterm_version(&self) -> Result<Option<String>> {
        let out = self.exec("PATH=\"$HOME/.local/bin:$PATH\" mterm --version").await?;
        if out.status != Some(0) {
            return Ok(None);
        }
        // Solo la primera línea («mterm 0.1.0»): lo demás no se enseña.
        let text = String::from_utf8_lossy(&out.stdout);
        Ok(Some(text.lines().next().unwrap_or("").trim().chars().take(200).collect()))
    }

    /// Añade la línea pública al `authorized_keys` del servidor (si no estaba).
    /// Pensado para la primera conexión, con contraseña.
    pub async fn install_key(&self, public_line: &str) -> Result<()> {
        let script = install_key_script(public_line)?;
        let out = self.exec(&script).await?;
        if out.status == Some(KEY_OTHER_OPTIONS as u32) {
            bail!("{KEY_OTHER_OPTIONS_TEXT}");
        }
        if out.status != Some(0) {
            bail!("no se pudo instalar la clave: {}", crate::daemon::clip(String::from_utf8_lossy(&out.stderr).trim()));
        }
        Ok(())
    }

    pub async fn close(&self) {
        let _ = self.handle.disconnect(Disconnect::ByApplication, "", "es").await;
    }

    /// Empieza a subir un fichero a la carpeta `dir` del servidor (`~`, `~/algo`, absoluta, o
    /// relativa a la carpeta personal) con el nombre `name`. Va por un canal propio de esta
    /// conexión, con `cat` al otro lado: sirve igual con mterm que con un shell SSH normal, y
    /// no pide SFTP. Lo que se manda con [`Upload::write`] cae en un `.part` junto al destino;
    /// [`Upload::finish`] comprueba que llegó entero y le pone el nombre definitivo.
    pub async fn upload_start(&self, dir: &str, name: &str, overwrite: bool) -> Result<Upload, UploadError> {
        let name = upload_name(name)?;
        let suffix = part_suffix();
        let script = upload_script(dir, &name, &suffix, overwrite)?;
        let mut ch = self.handle.channel_open_session().await.context("abrir canal")?;
        let ready = async {
            ch.exec(true, script).await.context("ejecutar")?;
            let (mut out, mut err, mut status) = (Vec::new(), Vec::new(), None);
            while let Some(msg) = ch.wait().await {
                match msg {
                    ChannelMsg::Data { data } => {
                        out.extend_from_slice(&data);
                        if let Some(path) = upload_ready(&out) {
                            return Ok(path);
                        }
                    }
                    ChannelMsg::ExtendedData { data, ext: 1 } => err.extend_from_slice(&data),
                    ChannelMsg::ExitStatus { exit_status } => status = Some(exit_status),
                    _ => {}
                }
                if out.len() + err.len() > UPLOAD_MAX_ANSWER {
                    return Err(anyhow!("el servidor contestó algo inesperado al preparar la subida").into());
                }
            }
            let detail = crate::daemon::clip(String::from_utf8_lossy(&err).trim());
            Err(match status {
                Some(UPLOAD_NO_DIR) => anyhow!("la carpeta {} no existe en el servidor (o no se puede entrar)", shown_dir(dir)).into(),
                Some(UPLOAD_EXISTS) => UploadError::Exists(name.clone()),
                Some(UPLOAD_IS_DIR) => anyhow!("«{name}» ya existe en esa carpeta y es una carpeta").into(),
                Some(UPLOAD_NO_WRITE) => anyhow!("no se puede escribir en {}: {detail}", shown_dir(dir)).into(),
                _ => anyhow!("no se pudo preparar la subida: {detail}").into(),
            })
        };
        let res = tokio::time::timeout(EXEC_TIMEOUT, ready).await;
        let path = match res {
            Ok(Ok(path)) => path,
            other => {
                let _ = ch.close().await;
                return Err(other.map_err(|_| anyhow!("el servidor no contestó en {} s", EXEC_TIMEOUT.as_secs()))?.err().unwrap_or_else(|| anyhow!("subida no preparada").into()));
            }
        };
        let tmp = format!("{path}{suffix}");
        Ok(Upload { remote: self.clone(), ch, path, tmp, sent: 0 })
    }
}

/// Por qué no empezó una subida.
#[derive(Debug)]
pub enum UploadError {
    /// Ya hay un fichero con ese nombre: preguntar y, si acaso, repetir con `overwrite`.
    Exists(String),
    Other(anyhow::Error),
}

impl From<anyhow::Error> for UploadError {
    fn from(e: anyhow::Error) -> Self {
        UploadError::Other(e)
    }
}

impl std::fmt::Display for UploadError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            UploadError::Exists(name) => write!(f, "«{name}» ya existe en esa carpeta"),
            UploadError::Other(e) => write!(f, "{e:#}"),
        }
    }
}

impl std::error::Error for UploadError {}

/// Una subida en marcha ([`Remote::upload_start`]).
pub struct Upload {
    remote: Remote,
    ch: russh::Channel<client::Msg>,
    /// Ruta absoluta que tendrá el fichero en el servidor.
    path: String,
    /// Donde se escribe mientras tanto.
    tmp: String,
    sent: u64,
}

impl Upload {
    /// Ruta absoluta de destino, según el servidor.
    pub fn path(&self) -> &str {
        &self.path
    }

    pub fn sent(&self) -> u64 {
        self.sent
    }

    /// Manda un trozo. Espera si el servidor va más lento (la ventana del canal): quien
    /// llama no acumula el fichero en memoria.
    pub async fn write(&mut self, data: &[u8]) -> Result<()> {
        match tokio::time::timeout(UPLOAD_STALL, self.ch.data(data)).await {
            Ok(Ok(())) => {
                self.sent += data.len() as u64;
                Ok(())
            }
            Ok(Err(_)) => {
                // `cat` murió (disco lleno, cuota…) o se cortó la conexión: lo que dijera.
                let why = self.stderr_so_far().await;
                bail!("el servidor dejó de aceptar el fichero{}", if why.is_empty() { String::new() } else { format!(": {why}") })
            }
            Err(_) => bail!("el servidor no acepta datos desde hace {} s", UPLOAD_STALL.as_secs()),
        }
    }

    /// Lo que el canal tuviera pendiente por stderr, sin esperar más de un momento.
    async fn stderr_so_far(&mut self) -> String {
        let mut err = Vec::new();
        let read = async {
            while let Some(msg) = self.ch.wait().await {
                if let ChannelMsg::ExtendedData { data, ext: 1 } = msg {
                    err.extend_from_slice(&data);
                    if err.len() > UPLOAD_MAX_ANSWER {
                        break;
                    }
                }
            }
        };
        let _ = tokio::time::timeout(Duration::from_secs(1), read).await;
        crate::daemon::clip(String::from_utf8_lossy(&err).trim())
    }

    /// Cierra la subida: comprueba en el servidor que llegaron todos los bytes y le pone al
    /// fichero su nombre. Devuelve la ruta absoluta. Sin esa comprobación, un corte a media
    /// subida dejaría un fichero truncado con el nombre bueno (`cat` acaba «bien» al cerrarse
    /// su entrada).
    pub async fn finish(mut self) -> Result<String> {
        let ended = async {
            self.ch.eof().await.context("cerrar el envío")?;
            let (mut err, mut status) = (Vec::new(), None);
            while let Some(msg) = self.ch.wait().await {
                match msg {
                    ChannelMsg::ExtendedData { data, ext: 1 } if err.len() < UPLOAD_MAX_ANSWER => err.extend_from_slice(&data),
                    ChannelMsg::ExitStatus { exit_status } => status = Some(exit_status),
                    _ => {}
                }
            }
            if status != Some(0) {
                bail!("el servidor no pudo guardar el fichero: {}", crate::daemon::clip(String::from_utf8_lossy(&err).trim()));
            }
            Ok(())
        };
        let ended = tokio::time::timeout(EXEC_TIMEOUT, ended).await.unwrap_or_else(|_| Err(anyhow!("el servidor no contestó en {} s", EXEC_TIMEOUT.as_secs())));
        if let Err(e) = ended {
            self.discard().await;
            return Err(e);
        }
        let (t, f) = (shell_quote(&self.tmp), shell_quote(&self.path));
        let check = format!("if [ $(wc -c < {t}) -eq {n} ]; then mv -f -- {t} {f}; else rm -f -- {t}; exit {UPLOAD_SHORT}; fi", n = self.sent);
        let out = self.remote.exec(&format!("sh -c {}", shell_quote(&check))).await?;
        match out.status {
            Some(0) => Ok(self.path),
            Some(UPLOAD_SHORT) => bail!("el fichero llegó incompleto al servidor; no se ha guardado"),
            _ => bail!("no se pudo dejar el fichero en su sitio: {}", crate::daemon::clip(String::from_utf8_lossy(&out.stderr).trim())),
        }
    }

    /// Cancela: cierra el canal y borra lo que hubiera llegado.
    pub async fn abort(self) {
        self.discard().await;
    }

    async fn discard(&self) {
        let _ = self.ch.close().await;
        let rm = format!("rm -f -- {}", shell_quote(&self.tmp));
        let _ = tokio::time::timeout(Duration::from_secs(5), self.remote.exec(&format!("sh -c {}", shell_quote(&rm)))).await;
    }
}

/// Sin datos aceptados en este tiempo, la subida se da por colgada.
const UPLOAD_STALL: Duration = Duration::from_secs(60);
/// Tope de lo que se lee del servidor al preparar una subida (ruido de un `.bashrc` incluido).
const UPLOAD_MAX_ANSWER: usize = 64 * 1024;
/// Marca de la línea con la que el script dice que ya espera los datos, y dónde irán.
const UPLOAD_MARK: &str = "MTERM-UP ";
// Códigos de salida del script de [`upload_script`] (y del de [`Upload::finish`]).
const UPLOAD_NO_DIR: u32 = 3;
const UPLOAD_EXISTS: u32 = 4;
const UPLOAD_IS_DIR: u32 = 5;
const UPLOAD_NO_WRITE: u32 = 6;
const UPLOAD_SHORT: u32 = 7;

/// El nombre con el que se guarda: sin carpetas (lo elige otra app del móvil, no es de
/// fiar) ni caracteres de control, y que no sea `.` ni `..`.
fn upload_name(name: &str) -> Result<String> {
    let base = name.rsplit(['/', '\\']).next().unwrap_or("");
    let clean: String = base.chars().filter(|c| !c.is_control()).collect();
    let clean = clean.trim();
    if clean.is_empty() || clean == "." || clean == ".." {
        bail!("nombre de fichero no válido");
    }
    if clean.len() > 240 {
        bail!("nombre de fichero demasiado largo");
    }
    Ok(clean.to_string())
}

/// Sufijo del fichero provisional: distinto en cada subida, para que dos a la vez del mismo
/// nombre no se pisen.
fn part_suffix() -> String {
    static N: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
    let t = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos() as u64).unwrap_or(0);
    format!(".{:08x}{:02x}.part", t as u32, N.fetch_add(1, std::sync::atomic::Ordering::Relaxed) as u8)
}

/// La carpeta como expresión de shell: `~` y `~/…` son la carpeta personal (entre comillas
/// la virgulilla no se expandiría); lo demás, literal.
fn dir_expr(dir: &str) -> Result<String> {
    let dir = dir.trim();
    if dir.chars().any(|c| c.is_control()) {
        bail!("carpeta con caracteres no válidos");
    }
    Ok(match dir {
        "" | "~" => "\"$HOME\"".to_string(),
        d => match d.strip_prefix("~/") {
            Some(rest) => format!("\"$HOME\"/{}", shell_quote(rest)),
            None => shell_quote(d),
        },
    })
}

fn shown_dir(dir: &str) -> &str {
    match dir.trim() {
        "" => "~",
        d => d,
    }
}

/// Script (POSIX, en una línea y con `sh -c`: el shell del usuario puede ser fish o csh)
/// que comprueba el destino, lo anuncia con [`UPLOAD_MARK`] y se queda copiando su entrada
/// al fichero provisional.
fn upload_script(dir: &str, name: &str, suffix: &str, overwrite: bool) -> Result<String> {
    let script = format!(
        "d={dir}; d=$(cd -- \"$d\" 2>/dev/null && pwd) || exit {UPLOAD_NO_DIR}; f=${{d%/}}/{name}; \
         [ -d \"$f\" ] && exit {UPLOAD_IS_DIR}; [ -e \"$f\" ] && [ {over} = 0 ] && exit {UPLOAD_EXISTS}; \
         t=$f{suffix}; true > \"$t\" || exit {UPLOAD_NO_WRITE}; printf '{UPLOAD_MARK}%s\\n' \"$f\"; exec cat > \"$t\"",
        dir = dir_expr(dir)?,
        name = shell_quote(name),
        over = u8::from(overwrite),
    );
    Ok(format!("sh -c {}", shell_quote(&script)))
}

/// La ruta de destino, cuando el script ya la ha anunciado en una línea entera.
fn upload_ready(out: &[u8]) -> Option<String> {
    let text = String::from_utf8_lossy(out);
    let line = text.split_inclusive('\n').find(|l| l.starts_with(UPLOAD_MARK) && l.ends_with('\n'))?;
    Some(line[UPLOAD_MARK.len()..].trim_end_matches(['\n', '\r']).to_string())
}

const MTERM: &str = "mterm proxy";

/// Plazo de una orden suelta (`mterm --version`, instalar la clave).
const EXEC_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(20);
/// Tope de lo que se guarda de la salida de una orden suelta.
const EXEC_MAX_OUTPUT: usize = 1 << 20;

/// El script que añade `public_line` a ~/.ssh/authorized_keys si no está ya.
fn install_key_script(public_line: &str) -> Result<String> {
    // Una línea: un salto partiría la entrada de authorized_keys. El resto (también
    // un apóstrofo en el comentario, «manu's portátil») va entre comillas de shell.
    if public_line.contains(['\n', '\r']) {
        bail!("clave pública con caracteres no válidos");
    }
    Ok(format!("umask 077; mkdir -p ~/.ssh && touch ~/.ssh/authorized_keys && {}", append_key_script(public_line)))
}

/// Shell POSIX que añade `line` a `~/.ssh/authorized_keys` si no está ya. Si el fichero no
/// acaba en salto de línea, pone uno antes: si no, la línea nueva se pegaría al comentario
/// de la última clave y OpenSSH no la vería. `printf` y no `echo`, que en dash y zsh
/// interpreta las barras invertidas.
///
/// Si la misma clave ya está con otras opciones (sin restricciones, o con ellas al quitarlas),
/// no se añade y sale con [KEY_OTHER_OPTIONS]: OpenSSH usa la primera línea que encaja, así que
/// la nueva no tendría efecto y «instalada» sería mentira. Va en un subshell: el comando se
/// pega también en un shell interactivo, y un `exit` lo cerraría.
pub fn append_key_script(line: &str) -> String {
    let q = shell_quote(line);
    let other = match key_blob(line) {
        // Con espacio o tabulador delante: el blob entero, no un trozo de otro.
        Some(blob) => format!(
            "if grep -v '^[[:space:]]*#' \"$f\" 2>/dev/null | grep -qF -e {sp} -e {tab}; then \
             echo 'mterm: {KEY_OTHER_OPTIONS_TEXT}' >&2; exit {KEY_OTHER_OPTIONS}; fi; ",
            sp = shell_quote(&format!(" {blob}")),
            tab = shell_quote(&format!("\t{blob}")),
        ),
        None => String::new(),
    };
    format!(
        "(f=~/.ssh/authorized_keys; grep -qxF -- {q} \"$f\" 2>/dev/null && exit 0; {other}\
         if [ -s \"$f\" ] && [ -n \"$(tail -c 1 \"$f\")\" ]; then echo >> \"$f\"; fi; printf '%s\\n' {q} >> \"$f\")"
    )
}

/// Código de salida del script de [append_key_script] cuando la clave ya está con otras opciones.
pub const KEY_OTHER_OPTIONS: i32 = 3;
const KEY_OTHER_OPTIONS_TEXT: &str =
    "esa clave ya está en ~/.ssh/authorized_keys con otras opciones; borra esa línea y vuelve a instalarla";

/// El blob en base64 de una línea de authorized_keys (`[opciones] tipo blob [comentario]`).
fn key_blob(line: &str) -> Option<&str> {
    let mut it = line.split_whitespace();
    while let Some(tok) = it.next() {
        if tok.starts_with("ssh-") || tok.starts_with("ecdsa-") || tok.starts_with("sk-") {
            return it.next().filter(|b| b.starts_with("AAAA"));
        }
    }
    None
}

/// Comillas simples de shell POSIX: `'` se escribe `'\''`.
pub fn shell_quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', r"'\''"))
}

#[cfg(test)]
mod tests {
    use super::*;

    const ECDSA: &str = "ecdsa-sha2-nistp256 AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTYAAABBBPBfcPI9cU3eVVDclSgVJU0CaKFKrRIX4gg3H9vJkL8TVUJdzNoUz39T2Mdk5DMBSG0cE2E6ywxGQyDtZCR47fA=";

    fn policy(dir: &std::path::Path, accept: Option<String>) -> HostKeyPolicy {
        HostKeyPolicy { known_hosts: dir.join("known_hosts"), accept }
    }

    fn ed25519() -> PublicKey {
        // Sin comentario, como llega del servidor (la igualdad lo compara).
        let mut k = crate::keys::generate("").unwrap().public_key().clone();
        k.set_comment("");
        k
    }

    fn tmp(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("mterm-hostkey-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn instalar_clave_con_apostrofo() {
        let home = std::env::temp_dir().join(format!("mterm-ik-{}", std::process::id()));
        std::fs::create_dir_all(&home).unwrap();
        let line = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample manu's portátil";
        let script = install_key_script(line).unwrap();
        for _ in 0..2 {
            let st = std::process::Command::new("sh").arg("-c").arg(&script).env("HOME", &home).status().unwrap();
            assert!(st.success());
        }
        let got = std::fs::read_to_string(home.join(".ssh/authorized_keys")).unwrap();
        std::fs::remove_dir_all(&home).ok();
        assert_eq!(got, format!("{line}\n"), "una sola vez y tal cual");
        assert!(install_key_script("a\nb").is_err());
    }

    #[test]
    fn instalar_clave_sin_salto_final_ni_echo() {
        let home = std::env::temp_dir().join(format!("mterm-ik-nl-{}", std::process::id()));
        std::fs::create_dir_all(home.join(".ssh")).unwrap();
        let prev = "ssh-ed25519 AAAAprevia manu@portatil";
        std::fs::write(home.join(".ssh/authorized_keys"), prev).unwrap();
        // Con una barra invertida en el comentario, que `echo` de dash interpretaría.
        let line = r"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample yo@pc\cosa";
        let script = install_key_script(line).unwrap();
        for _ in 0..2 {
            let st = std::process::Command::new("sh").arg("-c").arg(&script).env("HOME", &home).status().unwrap();
            assert!(st.success());
        }
        let got = std::fs::read_to_string(home.join(".ssh/authorized_keys")).unwrap();
        std::fs::remove_dir_all(&home).ok();
        assert_eq!(got, format!("{prev}\n{line}\n"), "en su propia línea, una sola vez y tal cual");
    }

    #[test]
    fn la_misma_clave_con_otras_opciones_no_se_da_por_instalada() {
        let home = std::env::temp_dir().join(format!("mterm-ik-op-{}", std::process::id()));
        std::fs::create_dir_all(home.join(".ssh")).unwrap();
        let blob = "AAAAC3NzaC1lZDI1NTE5AAAAIExample";
        let plain = format!("ssh-ed25519 {blob} movil");
        let restricted = format!("restrict,pty ssh-ed25519 {blob} movil");
        let run = |line: &str| {
            std::process::Command::new("sh").arg("-c").arg(install_key_script(line).unwrap()).env("HOME", &home).output().unwrap()
        };
        let keys = home.join(".ssh/authorized_keys");
        // Sin restricciones ya puesta: la restringida no se añade y sale con su código.
        std::fs::write(&keys, format!("{plain}\n")).unwrap();
        let out = run(&restricted);
        assert_eq!(out.status.code(), Some(KEY_OTHER_OPTIONS));
        assert!(String::from_utf8_lossy(&out.stderr).contains("otras opciones"));
        assert_eq!(std::fs::read_to_string(&keys).unwrap(), format!("{plain}\n"));
        // Y al revés.
        std::fs::write(&keys, format!("{restricted}\n")).unwrap();
        assert_eq!(run(&plain).status.code(), Some(KEY_OTHER_OPTIONS));
        // La misma línea exacta sigue siendo «ya está»; una comentada no cuenta.
        assert!(run(&restricted).status.success());
        std::fs::write(&keys, format!("# {plain}\n")).unwrap();
        assert!(run(&restricted).status.success());
        let got = std::fs::read_to_string(&keys).unwrap();
        std::fs::remove_dir_all(&home).ok();
        assert_eq!(got, format!("# {plain}\n{restricted}\n"));
    }

    #[test]
    fn desconocido_se_acepta_y_luego_es_de_fiar() {
        let d = tmp("nuevo");
        let k = ed25519();
        let fp = fingerprint(&k);
        assert_eq!(host_key_verdict("h", 2222, &k, &policy(&d, None)).unwrap(), Some(HostKeyProblem::Unknown { fingerprint: fp.clone(), key_type: "ed25519" }));
        assert_eq!(host_key_verdict("h", 2222, &k, &policy(&d, Some(fp))).unwrap(), None);
        assert_eq!(host_key_verdict("h", 2222, &k, &policy(&d, None)).unwrap(), None);
    }

    #[test]
    fn sin_ssh_rsa_con_sha1() {
        let algs = host_key_algorithms();
        assert!(!algs.contains(&russh::keys::Algorithm::Rsa { hash: None }));
        assert!(algs.contains(&russh::keys::Algorithm::Rsa { hash: Some(russh::keys::HashAlg::Sha256) }));
        assert!(algs.contains(&russh::keys::Algorithm::Ed25519));
    }

    #[test]
    fn el_tipo_de_la_clave_del_servidor_va_con_la_huella() {
        assert_eq!(host_key_type(&ed25519()), "ed25519");
        let ecdsa = PublicKey::from_openssh(ECDSA).unwrap();
        assert_eq!(host_key_type(&ecdsa), "ecdsa");
        let d = tmp("tipo");
        assert!(matches!(host_key_verdict("h", 22, &ecdsa, &policy(&d, None)).unwrap(), Some(HostKeyProblem::Unknown { key_type: "ecdsa", .. })));
    }

    #[test]
    fn otra_clave_del_mismo_tipo_es_un_cambio() {
        let d = tmp("mismo");
        let k = ed25519();
        host_key_verdict("h", 22, &k, &policy(&d, Some(fingerprint(&k)))).unwrap();
        let otra = ed25519();
        assert!(matches!(host_key_verdict("h", 22, &otra, &policy(&d, None)).unwrap(), Some(HostKeyProblem::Changed { .. })));
    }

    #[test]
    fn clave_de_otro_tipo_para_un_servidor_conocido_es_un_cambio() {
        let d = tmp("otro-tipo");
        std::fs::write(d.join("known_hosts"), format!("[h]:2222 {ECDSA}\n")).unwrap();
        let k = ed25519();
        // Ni preguntando ni con la huella «aceptada» se cuela.
        assert!(matches!(host_key_verdict("h", 2222, &k, &policy(&d, None)).unwrap(), Some(HostKeyProblem::Changed { .. })));
        assert!(matches!(host_key_verdict("h", 2222, &k, &policy(&d, Some(fingerprint(&k)))).unwrap(), Some(HostKeyProblem::Changed { .. })));
        // Otro puerto del mismo host es otro servidor.
        assert!(matches!(host_key_verdict("h", 22, &k, &policy(&d, None)).unwrap(), Some(HostKeyProblem::Unknown { .. })));
    }
}
