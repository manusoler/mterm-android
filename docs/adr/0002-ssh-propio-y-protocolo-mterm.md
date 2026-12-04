# 0002 — SSH propio (russh) y protocolo de mterm por `mterm proxy`

**Estado:** aceptada · 2026-12-04

**Contexto.** `mterm-gui --ssh host` lanza el binario `ssh` con `mterm proxy`. En Android no hay `ssh`.

**Decisión.** SSH dentro de la app con `russh` (Rust puro, async con tokio), con el backend
criptográfico `ring` para no necesitar cmake/clang al compilar para Android. Sobre una conexión, un
canal `exec "mterm proxy"` por cada conexión al daemon. El protocolo y la réplica son los crates de
mterm, sin copiar código.

**Descartadas.** JSch/sshj en Kotlin: obligaría a reimplementar el protocolo (MessagePack por posición)
y la réplica en Kotlin y a mantener dos versiones. Mosh: el daemon ya da la persistencia.

**Consecuencias.** mterm-android depende de la versión del protocolo de mterm: si sube
`PROTOCOL_VERSION`, hay que recompilar la app con el mterm nuevo.
