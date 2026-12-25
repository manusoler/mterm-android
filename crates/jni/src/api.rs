//! Las funciones `extern "system"` que ve Java. Solo convierten tipos y errores;
//! la lógica está en [`crate::bridge`].
//!
//! Clase: `es.mterm.android.core.Native` (métodos `@JvmStatic external`).

#![allow(non_snake_case)]

use crate::bridge::{self, ConnH, ConnectArgs, Failure, RemoteH, Res, UploadH, WatchH};
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jint, jintArray, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::sync::Arc;
use std::time::Duration;

const EXCEPTION: &str = "es/mterm/android/core/MtermException";

// ── Handles: un `Arc<T>` como puntero ──

fn into_handle<T>(v: T) -> jlong {
    Arc::into_raw(Arc::new(v)) as jlong
}

/// Una referencia propia al objeto del handle (no lo consume).
fn get<T>(h: jlong) -> Option<Arc<T>> {
    if h == 0 {
        return None;
    }
    let p = h as *const T;
    // SAFETY: `h` salió de `into_handle::<T>` y Kotlin no lo usa tras `free`.
    unsafe {
        Arc::increment_strong_count(p);
        Some(Arc::from_raw(p))
    }
}

/// Suelta la referencia del handle (el objeto vive mientras otra llamada lo use).
fn free<T>(h: jlong) {
    if h != 0 {
        // SAFETY: ídem; se llama una sola vez por handle.
        unsafe { drop(Arc::from_raw(h as *const T)) }
    }
}

// ── Conversión de tipos y errores ──

fn throw(env: &mut JNIEnv, f: Failure) {
    let _ = env.throw_new(EXCEPTION, format!("{}\n{}", f.kind, f.detail));
}

fn string(env: &mut JNIEnv, s: &JString) -> Option<String> {
    if s.is_null() {
        return None;
    }
    env.get_string(s).ok().map(Into::into)
}

fn jstr(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Resultado con valor → valor o excepción (y un valor nulo de relleno).
fn ret<T>(env: &mut JNIEnv, r: Res<T>, ok: impl FnOnce(&mut JNIEnv, T) -> jlong) -> jlong {
    match r {
        Ok(v) => ok(env, v),
        Err(f) => {
            throw(env, f);
            0
        }
    }
}

fn ret_str(env: &mut JNIEnv, r: Res<String>) -> jstring {
    match r {
        Ok(s) => jstr(env, &s),
        Err(f) => {
            throw(env, f);
            std::ptr::null_mut()
        }
    }
}

fn closed() -> Failure {
    Failure { kind: "error", detail: "conexión cerrada".into() }
}

// ───────────────────────────── Claves ─────────────────────────────

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_generateKey(mut env: JNIEnv, _: JClass, comment: JString) -> jstring {
    let comment = string(&mut env, &comment).unwrap_or_default();
    let r = bridge::generate_key(&comment);
    ret_str(&mut env, r)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_publicLine(mut env: JNIEnv, _: JClass, pem: JString, passphrase: JString, restricted: jboolean) -> jstring {
    let pem = string(&mut env, &pem).unwrap_or_default();
    let pass = string(&mut env, &passphrase);
    let r = bridge::public_line(&pem, pass.as_deref(), restricted == JNI_TRUE);
    ret_str(&mut env, r)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_normalizeKey(mut env: JNIEnv, _: JClass, pem: JString, passphrase: JString) -> jstring {
    let pem = string(&mut env, &pem).unwrap_or_default();
    let pass = string(&mut env, &passphrase).filter(|p| !p.is_empty());
    let r = bridge::normalize_key(&pem, pass.as_deref());
    ret_str(&mut env, r)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_installCommand(mut env: JNIEnv, _: JClass, line: JString) -> jstring {
    let line = string(&mut env, &line).unwrap_or_default();
    jstr(&mut env, &bridge::install_command(&line))
}

/// La app pasa a primer o segundo plano: cada cuánto se comprueban las conexiones.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_setForeground(_: JNIEnv, _: JClass, fg: jboolean) {
    mterm_mobile_core::ssh::set_foreground(fg == JNI_TRUE);
}

// ───────────────────────────── Servidores ─────────────────────────────

#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_es_mterm_android_core_Native_connect(
    mut env: JNIEnv,
    _: JClass,
    host: JString,
    port: jint,
    user: JString,
    key_pem: JString,
    password: JString,
    known_hosts: JString,
    accept: JString,
) -> jlong {
    let host = string(&mut env, &host).unwrap_or_default();
    let user = string(&mut env, &user).unwrap_or_default();
    let key_pem = string(&mut env, &key_pem);
    let password = string(&mut env, &password);
    let known_hosts = string(&mut env, &known_hosts).unwrap_or_default();
    let accept = string(&mut env, &accept);
    let r = bridge::connect(ConnectArgs {
        host: &host,
        port: port.clamp(1, 65535) as u16,
        user: &user,
        key_pem: key_pem.as_deref(),
        password: password.as_deref(),
        known_hosts: &known_hosts,
        accept: accept.as_deref(),
    });
    ret(&mut env, r, |_, h| into_handle(h))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_remoteMtermVersion(mut env: JNIEnv, _: JClass, h: jlong) -> jstring {
    let r = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.mterm_version());
    match r {
        Ok(Some(v)) => jstr(&mut env, &v),
        Ok(None) => std::ptr::null_mut(),
        Err(f) => {
            throw(&mut env, f);
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_remoteListSessions(mut env: JNIEnv, _: JClass, h: jlong) -> jstring {
    let r = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.list_sessions());
    ret_str(&mut env, r)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_remoteListAgents(mut env: JNIEnv, _: JClass, h: jlong) -> jstring {
    let r = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.list_agents());
    ret_str(&mut env, r)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_remoteInstallKey(mut env: JNIEnv, _: JClass, h: jlong, line: JString) {
    let line = string(&mut env, &line).unwrap_or_default();
    if let Err(f) = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.install_key(&line)) {
        throw(&mut env, f);
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_remoteExec(mut env: JNIEnv, _: JClass, h: jlong, command: JString) -> jstring {
    let command = string(&mut env, &command).unwrap_or_default();
    let r = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.exec(&command));
    ret_str(&mut env, r)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_remoteIsClosed(_env: JNIEnv, _: JClass, h: jlong) -> jboolean {
    match get::<RemoteH>(h) {
        Some(r) if !r.is_closed() => JNI_FALSE,
        _ => JNI_TRUE,
    }
}

/// Cierra la conexión SSH y suelta el handle.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_remoteClose(_env: JNIEnv, _: JClass, h: jlong) {
    if let Some(r) = get::<RemoteH>(h) {
        r.close();
    }
    free::<RemoteH>(h);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_attach(mut env: JNIEnv, _: JClass, h: jlong, session: JString, cols: jint, rows: jint) -> jlong {
    let session = string(&mut env, &session).unwrap_or_else(|| "default".into());
    let r = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.attach(&session, cols.max(1) as u16, rows.max(1) as u16));
    ret(&mut env, r, |_, c| into_handle(c))
}

/// Capacidades del daemon, en JSON (`["single-pane", …]`).
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_remoteFeatures(mut env: JNIEnv, _: JClass, h: jlong) -> jstring {
    let r = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.features()).map(|f| serde_json::Value::from(f).to_string());
    ret_str(&mut env, r)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_watchAgents(mut env: JNIEnv, _: JClass, h: jlong) -> jlong {
    let r = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.watch_agents());
    ret(&mut env, r, |_, w| into_handle(w))
}

/// La próxima lista de agentes (JSON), `null` si no llegó ninguna en el plazo;
/// lanza si se cortó.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_watchPoll(mut env: JNIEnv, _: JClass, h: jlong, timeout_ms: jint) -> jstring {
    let timeout = std::time::Duration::from_millis(timeout_ms.max(0) as u64);
    match get::<WatchH>(h).ok_or_else(closed).and_then(|w| w.poll(timeout)) {
        Ok(Some(json)) => jstr(&mut env, &json),
        Ok(None) => std::ptr::null_mut(),
        Err(f) => {
            throw(&mut env, f);
            std::ptr::null_mut()
        }
    }
}

/// Hace volver al `watchPoll` en curso: para cancelar sin esperar a su plazo.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_watchWake(_env: JNIEnv, _: JClass, h: jlong) {
    if let Some(w) = get::<WatchH>(h) {
        w.wake();
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_watchClose(_env: JNIEnv, _: JClass, h: jlong) {
    if let Some(w) = get::<WatchH>(h) {
        w.close();
    }
    free::<WatchH>(h);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_openShell(mut env: JNIEnv, _: JClass, h: jlong, cols: jint, rows: jint) -> jlong {
    let r = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.open_shell(cols.max(1) as u16, rows.max(1) as u16));
    ret(&mut env, r, |_, c| into_handle(c))
}

// ───────────────────────────── Subir ficheros ─────────────────────────────

/// Empieza una subida a `dir` (carpeta del servidor) con el nombre `name`. Lanza `exists`
/// si ya hay un fichero así y `overwrite` es falso.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_uploadStart(mut env: JNIEnv, _: JClass, h: jlong, dir: JString, name: JString, overwrite: jboolean) -> jlong {
    let dir = string(&mut env, &dir).unwrap_or_default();
    let name = string(&mut env, &name).unwrap_or_default();
    let r = get::<RemoteH>(h).ok_or_else(closed).and_then(|r| r.upload(&dir, &name, overwrite == JNI_TRUE));
    ret(&mut env, r, |_, u| into_handle(u))
}

/// Ruta absoluta que tendrá el fichero en el servidor.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_uploadPath(mut env: JNIEnv, _: JClass, h: jlong) -> jstring {
    match get::<UploadH>(h) {
        Some(u) => jstr(&mut env, &u.path),
        None => std::ptr::null_mut(),
    }
}

/// Manda los primeros `len` bytes de `data`. Bloquea mientras el servidor no dé abasto.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_uploadWrite(mut env: JNIEnv, _: JClass, h: jlong, data: JByteArray, len: jint) {
    let mut buf = vec![0i8; len.max(0) as usize];
    let r = match env.get_byte_array_region(&data, 0, &mut buf) {
        Ok(()) => {
            // SAFETY: `i8` y `u8` tienen el mismo tamaño y alineación.
            let bytes = unsafe { std::slice::from_raw_parts(buf.as_ptr() as *const u8, buf.len()) };
            get::<UploadH>(h).ok_or_else(closed).and_then(|u| u.write(bytes))
        }
        // Ya hay una excepción de Java pendiente (índices fuera del array).
        Err(_) => return,
    };
    if let Err(f) = r {
        throw(&mut env, f);
    }
}

/// Cierra la subida y devuelve la ruta del fichero ya en su sitio.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_uploadFinish(mut env: JNIEnv, _: JClass, h: jlong) -> jstring {
    let r = get::<UploadH>(h).ok_or_else(closed).and_then(|u| u.finish());
    ret_str(&mut env, r)
}

/// Suelta el handle; si la subida no había terminado, la cancela.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_uploadClose(_env: JNIEnv, _: JClass, h: jlong) {
    if let Some(u) = get::<UploadH>(h) {
        u.close();
    }
    free::<UploadH>(h);
}

// ───────────────────────────── Conexiones ─────────────────────────────

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connInput(env: JNIEnv, _: JClass, h: jlong, data: JByteArray) {
    if let (Some(c), Ok(bytes)) = (get::<ConnH>(h), env.convert_byte_array(&data)) {
        c.input(bytes);
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connResize(_env: JNIEnv, _: JClass, h: jlong, cols: jint, rows: jint) {
    if let Some(c) = get::<ConnH>(h) {
        c.resize(cols.max(1) as u16, rows.max(1) as u16);
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connSetActive(_env: JNIEnv, _: JClass, h: jlong, active: jboolean) {
    if let Some(c) = get::<ConnH>(h) {
        c.set_active(active == JNI_TRUE);
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connCommand(mut env: JNIEnv, _: JClass, h: jlong, text: JString) -> jboolean {
    let text = string(&mut env, &text).unwrap_or_default();
    match get::<ConnH>(h) {
        Some(c) if c.command(&text) => JNI_TRUE,
        _ => JNI_FALSE,
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connIsShell(_env: JNIEnv, _: JClass, h: jlong) -> jboolean {
    match get::<ConnH>(h) {
        Some(c) if c.is_shell() => JNI_TRUE,
        _ => JNI_FALSE,
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connHost(mut env: JNIEnv, _: JClass, h: jlong) -> jstring {
    match get::<ConnH>(h).and_then(|c| c.host()) {
        Some(host) => jstr(&mut env, &host),
        None => std::ptr::null_mut(),
    }
}

/// Directorio del pane que se ve, o `null` si no se sabe (puede preguntar al daemon: bloquea).
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connCwd(mut env: JNIEnv, _: JClass, h: jlong) -> jstring {
    match get::<ConnH>(h).and_then(|c| c.cwd()) {
        Some(dir) => jstr(&mut env, &dir),
        None => std::ptr::null_mut(),
    }
}

/// Hace volver al `connPoll` en curso: para cerrar sin esperar a su plazo.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connWake(_env: JNIEnv, _: JClass, h: jlong) {
    if let Some(c) = get::<ConnH>(h) {
        c.wake();
    }
}

/// Bloquea hasta `timeout_ms`; `null` si no pasó nada.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connPoll(mut env: JNIEnv, _: JClass, h: jlong, timeout_ms: jint) -> jstring {
    let Some(c) = get::<ConnH>(h) else { return jstr(&mut env, r#"[{"t":"disconnected","error":null}]"#) };
    match c.poll(Duration::from_millis(timeout_ms.max(0) as u64)) {
        Some(json) => jstr(&mut env, &json),
        None => std::ptr::null_mut(),
    }
}

/// Foto empaquetada (`bridge::pack`) del pane (0 = enfocado); `null` si aún no hay.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connSnapshot(env: JNIEnv, _: JClass, h: jlong, pane: jint) -> jintArray {
    let Some(s) = get::<ConnH>(h).and_then(|c| c.snapshot(pane.max(0) as u32)) else { return std::ptr::null_mut() };
    let packed = bridge::pack(&s);
    let Ok(arr) = env.new_int_array(packed.len() as i32) else { return std::ptr::null_mut() };
    if env.set_int_array_region(&arr, 0, &packed).is_err() {
        return std::ptr::null_mut();
    }
    arr.into_raw()
}

/// Texto de la pantalla del pane (copiar); con `unwrap`, uniendo las líneas que partió el agente.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connText(mut env: JNIEnv, _: JClass, h: jlong, pane: jint, unwrap: jboolean) -> jstring {
    let text = get::<ConnH>(h).and_then(|c| c.snapshot(pane.max(0) as u32)).map(|s| if unwrap != 0 { s.text_unwrapped() } else { s.text() }).unwrap_or_default();
    jstr(&mut env, &text)
}

/// Se desconecta (la sesión sigue en el servidor) y suelta el handle.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_connClose(_env: JNIEnv, _: JClass, h: jlong) {
    if let Some(c) = get::<ConnH>(h) {
        c.close();
    }
    free::<ConnH>(h);
}

/// Pantalla de muestra empaquetada (`bridge::preview`), sin conexión.
#[unsafe(no_mangle)]
pub extern "system" fn Java_es_mterm_android_core_Native_preview(env: JNIEnv, _: JClass, data: JByteArray, cols: jint, rows: jint) -> jintArray {
    let bytes = env.convert_byte_array(&data).unwrap_or_default();
    let packed = bridge::preview(&bytes, cols.max(1) as u16, rows.max(1) as u16);
    let Ok(arr) = env.new_int_array(packed.len() as i32) else { return std::ptr::null_mut() };
    if env.set_int_array_region(&arr, 0, &packed).is_err() {
        return std::ptr::null_mut();
    }
    arr.into_raw()
}
