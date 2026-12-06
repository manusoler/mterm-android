//! Respaldo para servidores sin mterm: un shell SSH de toda la vida.
//!
//! Aquí no hay daemon que emule: los bytes del shell llegan crudos y es el
//! móvil quien los interpreta, con la misma emulación VT de mterm (`vt`).
//! No sobrevive a una desconexión (para eso está mterm en el servidor).

use crate::Update;
use crate::ssh::Remote;
use anyhow::{Context, Result};
use russh::ChannelMsg;
use std::sync::{Arc, Mutex};
use tokio::sync::mpsc;
use vt::Terminal;

enum Msg {
    Input(Vec<u8>),
    Resize(u16, u16),
    Close,
}

pub struct Shell {
    pub term: Arc<Mutex<Terminal>>,
    tx: mpsc::UnboundedSender<Msg>,
}

/// Id de pane de las `Update` de un shell (solo hay uno).
pub const SHELL_PANE: protocol::PaneId = 1;

impl Shell {
    pub fn input(&self, data: Vec<u8>) {
        let _ = self.tx.send(Msg::Input(data));
    }

    pub fn resize(&self, cols: u16, rows: u16) {
        let _ = self.tx.send(Msg::Resize(cols, rows));
    }

    pub fn close(&self) {
        let _ = self.tx.send(Msg::Close);
    }
}

pub async fn open(remote: &Remote, cols: u16, rows: u16, updates: mpsc::UnboundedSender<Update>) -> Result<Shell> {
    let ch = remote.session_channel().await?;
    ch.request_pty(true, "xterm-256color", cols.into(), rows.into(), 0, 0, &[]).await.context("pedir una pty")?;
    ch.request_shell(true).await.context("abrir el shell")?;
    let (mut rd, wr) = ch.split();
    let term = Arc::new(Mutex::new(Terminal::new(cols.into(), rows.into())));
    let (tx, mut rx) = mpsc::unbounded_channel();

    // Lo que el emulador tiene que contestar al programa (posición del cursor,
    // atributos del terminal…) va por el mismo camino que las teclas.
    let replies = tx.clone();
    let shared = term.clone();
    tokio::spawn(async move {
        let mut exit = None;
        while let Some(msg) = rd.wait().await {
            match msg {
                ChannelMsg::Data { data } => {
                    let (rows, events, answer) = {
                        let mut t = shared.lock().unwrap();
                        t.feed(&data);
                        let rows = match t.take_damage() {
                            vt::Damage::Full => (0..t.grid().lines as u16).collect(),
                            vt::Damage::Rows(r) => r.into_iter().map(|r| r as u16).collect(),
                        };
                        (rows, t.take_events(), t.take_responses())
                    };
                    if !answer.is_empty() {
                        let _ = replies.send(Msg::Input(answer));
                    }
                    let mut alive = updates.send(Update::Screen { pane: SHELL_PANE, rows }).is_ok();
                    for mut event in events {
                        // Sin daemon de por medio, el mismo recorte que en ese camino.
                        crate::daemon::clip_event(&mut event);
                        alive &= updates.send(Update::Event { pane: SHELL_PANE, event }).is_ok();
                    }
                    if !alive {
                        return;
                    }
                }
                ChannelMsg::ExitStatus { exit_status } => exit = Some(exit_status as i32),
                _ => {}
            }
        }
        let _ = updates.send(Update::PaneExited { pane: SHELL_PANE, exit_code: exit });
        let _ = updates.send(Update::Disconnected(None));
    });

    let shared = term.clone();
    tokio::spawn(async move {
        while let Some(msg) = rx.recv().await {
            let ok = match msg {
                Msg::Input(data) => wr.data_bytes(data).await.is_ok(),
                Msg::Resize(cols, rows) => {
                    shared.lock().unwrap().resize(cols.into(), rows.into());
                    wr.window_change(cols.into(), rows.into(), 0, 0).await.is_ok()
                }
                Msg::Close => false,
            };
            if !ok {
                let _ = wr.close().await;
                break;
            }
        }
    });

    Ok(Shell { term, tx })
}
