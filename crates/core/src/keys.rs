//! La clave SSH del dispositivo.
//!
//! La app genera una ed25519 propia la primera vez; el usuario copia la
//! pública al `authorized_keys` de sus servidores (o la app la instala con la
//! contraseña una sola vez, ver [`crate::ssh::Remote::install_key`]). En
//! Android, la privada se guarda cifrada con una clave del Keystore: aquí
//! solo se (de)serializa en formato OpenSSH.

use anyhow::{Context, Result};
use russh::keys::ssh_key::{Algorithm, LineEnding, PrivateKey};

/// Clave nueva ed25519 con un comentario (p. ej. "mterm-android@pixel").
pub fn generate(comment: &str) -> Result<PrivateKey> {
    let mut key = PrivateKey::random(&mut rand::rng(), Algorithm::Ed25519).context("generar la clave")?;
    key.set_comment(comment);
    Ok(key)
}

/// Privada en formato OpenSSH (`-----BEGIN OPENSSH PRIVATE KEY-----`).
pub fn to_openssh(key: &PrivateKey) -> Result<String> {
    Ok(key.to_openssh(LineEnding::LF).context("serializar la clave")?.to_string())
}

/// Lee una privada OpenSSH (también una importada del PC, con frase si la tiene).
pub fn from_openssh(text: &str, passphrase: Option<&str>) -> Result<PrivateKey> {
    russh::keys::decode_secret_key(text, passphrase).context("leer la clave privada")
}

/// Línea para `authorized_keys`: `ssh-ed25519 AAAA… comentario`.
pub fn public_line(key: &PrivateKey) -> Result<String> {
    key.public_key().to_openssh().context("serializar la clave pública")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ida_y_vuelta() {
        let k = generate("prueba@movil").unwrap();
        let back = from_openssh(&to_openssh(&k).unwrap(), None).unwrap();
        assert_eq!(k.public_key(), back.public_key());
        let line = public_line(&k).unwrap();
        assert!(line.starts_with("ssh-ed25519 ") && line.ends_with(" prueba@movil"), "{line}");
    }
}
