//! Puente JNI: lo que la app (Kotlin, `es.mterm.android.core.Native`) llama.
//!
//! Reglas:
//! - Las funciones **bloquean** (red): Kotlin las llama desde `Dispatchers.IO`,
//!   nunca desde el hilo de la interfaz. Por dentro, un runtime de tokio global.
//! - Los objetos vivos (conexiones SSH, sesiones) viajan como `long`: un
//!   `Arc` convertido en puntero. Cada llamada toma su propia referencia, así
//!   que cerrar desde un hilo mientras otro sondea no libera nada en uso.
//!   Kotlin no debe usar un handle después de cerrarlo (lo garantiza su envoltorio).
//! - Errores: excepción `MtermException` con mensaje `tipo\ndetalle`
//!   (`hostkey-unknown`, `hostkey-changed`, `auth`, `error`).
//! - Estructuras (sesiones, agentes, layout, eventos): JSON, que Android lee
//!   con `org.json` sin dependencias.

mod api;
pub mod bridge;

pub use bridge::*;
