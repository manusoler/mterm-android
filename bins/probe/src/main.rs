//! `mterm-probe`: el núcleo de la app, desde el PC.
//!
//! Sirve para probar contra servidores de verdad lo que hará el móvil sin
//! tener que compilar ni instalar una APK:
//!
//! ```sh
//! mterm-probe [-p PUERTO] [-k CLAVE] [--accept HUELLA] usuario@host info
//! mterm-probe … usuario@host attach [SESIÓN]   # pinta la pantalla y se desconecta
//! mterm-probe … usuario@host shell             # shell SSH normal (sin mterm)
//! mterm-probe … usuario@host put FICHERO [CARPETA]   # sube un fichero (a ~ si no se dice)
//! ```
//!
//! Usa su propio `known_hosts` (`~/.local/state/mterm-probe/known_hosts`),
//! como hará la app: un servidor nuevo falla con su huella y hay que repetir
//! con `--accept HUELLA`.

use anyhow::{Context, Result, bail};
use mterm_mobile_core::screen::{Snapshot, Theme};
use mterm_mobile_core::ssh::{Auth, ConnectError, HostKeyPolicy, HostKeyProblem, Remote, Server};
use mterm_mobile_core::{daemon, keys, shell};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::mpsc;

const USO: &str = "uso: mterm-probe [-p PUERTO] [-k CLAVE] [--accept HUELLA] usuario@host (info | attach [SESIÓN] | shell | put FICHERO [CARPETA])";

#[tokio::main]
async fn main() -> Result<()> {
    let mut args = std::env::args().skip(1);
    let home = PathBuf::from(std::env::var_os("HOME").context("sin $HOME")?);
    let (mut port, mut key_path, mut accept, mut rest) = (22u16, home.join(".ssh/id_ed25519"), None, Vec::new());
    while let Some(a) = args.next() {
        match a.as_str() {
            "-p" => port = args.next().context(USO)?.parse()?,
            "-k" => key_path = args.next().context(USO)?.into(),
            "--accept" => accept = Some(args.next().context(USO)?),
            "-h" | "--help" => {
                println!("{USO}");
                return Ok(());
            }
            _ => rest.push(a),
        }
    }
    let [target, cmd, extra @ ..] = rest.as_slice() else { bail!(USO) };
    let (user, host) = target.split_once('@').context(USO)?;
    let server = Server { host: host.into(), port, user: user.into() };

    let key = keys::from_openssh(&std::fs::read_to_string(&key_path).with_context(|| format!("leer {}", key_path.display()))?, None)?;
    let policy = HostKeyPolicy { known_hosts: home.join(".local/state/mterm-probe/known_hosts"), accept };
    let remote = match Remote::connect(&server, Auth::Key(Arc::new(key)), policy).await {
        Ok(r) => r,
        Err(ConnectError::HostKey(HostKeyProblem::Unknown { fingerprint, key_type })) => {
            bail!("servidor desconocido (clave {key_type}; compruébala con ssh-keygen -lf /etc/ssh/ssh_host_{key_type}_key.pub). Si la huella es la correcta, repite con:\n  --accept {fingerprint}")
        }
        Err(e) => bail!("{e}"),
    };

    match (cmd.as_str(), extra) {
        ("info", []) => {
            match remote.mterm_version().await? {
                None => println!("{host}: sin mterm (la app usará un shell SSH normal)"),
                Some(v) => {
                    println!("{host}: {v}");
                    for s in daemon::list_sessions(remote.proxy().await?).await? {
                        println!("  sesión {:<16} {} pestañas, {} panes, {} clientes", s.name, s.tabs, s.panes, s.clients);
                    }
                    for a in daemon::list_agents(remote.proxy().await?).await? {
                        println!("  agente {} {:<10} {} ({})", a.state.icon(), a.profile, a.state.label(), a.project);
                    }
                }
            }
        }
        ("attach", rest) => {
            let session = rest.first().map(String::as_str).unwrap_or("default");
            let (tx, mut rx) = mpsc::unbounded_channel();
            let a = daemon::attach(remote.proxy().await?, session, 80, 24, daemon::Caps::default(), tx).await?;
            println!("conectado a «{}» en {}", a.session, a.host);
            settle(&mut rx).await;
            {
                let v = a.view.lock().unwrap();
                println!("{} pestañas; pane enfocado {}", v.layout.tabs.len(), v.layout.focus);
                if let Some(r) = v.panes.get(&v.layout.focus) {
                    print_snapshot(&Snapshot::from_replica(&Theme::default(), r));
                }
            }
            a.detach();
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
        ("shell", []) => {
            let (tx, mut rx) = mpsc::unbounded_channel();
            let sh = shell::open(&remote, 80, 24, tx).await?;
            settle(&mut rx).await;
            sh.input(b"echo hola desde mterm-probe; uname -a\r".to_vec());
            settle(&mut rx).await;
            print_snapshot(&Snapshot::from_terminal(&Theme::default(), &sh.term.lock().unwrap()));
            sh.close();
        }
        ("put", [file, dir @ ..]) if dir.len() <= 1 => {
            let name = std::path::Path::new(file).file_name().context("falta el nombre del fichero")?.to_string_lossy().into_owned();
            let data = std::fs::read(file).with_context(|| format!("leer {file}"))?;
            let dir = dir.first().map(String::as_str).unwrap_or("~");
            // Como la app: si ya existe no se pisa (ella pregunta; aquí, se dice y ya).
            let mut up = remote.upload_start(dir, &name, false).await?;
            for chunk in data.chunks(64 * 1024) {
                up.write(chunk).await?;
            }
            println!("subido a {} ({} bytes)", up.finish().await?, data.len());
        }
        _ => bail!(USO),
    }
    remote.close().await;
    Ok(())
}

/// Espera a que la pantalla deje de cambiar un momento.
async fn settle(rx: &mut mpsc::UnboundedReceiver<mterm_mobile_core::Update>) {
    while let Ok(Some(_)) = tokio::time::timeout(Duration::from_millis(400), rx.recv()).await {}
}

fn print_snapshot(s: &Snapshot) {
    let bar = "─".repeat(s.cols as usize);
    println!("┌{bar}┐");
    for r in 0..s.rows {
        let t = s.row_text(r);
        println!("│{t}{}│", " ".repeat((s.cols as usize).saturating_sub(t.chars().count())));
    }
    println!("└{bar}┘");
}
