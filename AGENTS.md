# AGENTS.md

Guía para agentes que trabajan en **mterm-android**: app Android para conectarse a las sesiones
de mterm (y a shells SSH normales) de servidores remotos. Sin terminal local. Antes de tocar
nada, lee `docs/DESIGN.md`; el plan está en `docs/ROADMAP.md` y las decisiones, en `docs/adr/`.

Depende del repositorio hermano `../mterm` (crates `protocol` y `vt`, por ruta): tiene que estar
clonado al lado.

## Regla obligatoria: un commit después de cada cambio

**Después de cada cambio hay que hacer un commit**, sin esperar a que se pida.

1. Antes del commit, `cargo build` y `cargo test --workspace` tienen que pasar.
2. Haz un commit por cambio lógico. No mezcles cambios distintos en el mismo commit.
3. Escribe el mensaje en español con el formato `Área: descripción breve`. Por ejemplo:
   `núcleo: …`, `ssh: …`, `JNI: …`, `App: …`, `Docs: …`.
4. No hagas `git push` salvo que se pida.

## Comandos

```sh
cargo build                 # compilación de desarrollo (PC)
cargo test --workspace      # tests
cargo clippy --workspace    # no añadas avisos nuevos
cargo run -p mterm-probe -- usuario@host info   # probar el núcleo contra un servidor real
source scripts/android-env.sh && cargo ndk -t arm64-v8a build --release   # para Android
```

## Estructura

- `crates/core`: núcleo sin interfaz (SSH con russh, cliente del protocolo de mterm, shell de
  respaldo con `vt`, snapshots para pintar, claves).
- `bins/probe`: `mterm-probe`, el núcleo desde el PC.
- `android/` (pendiente): app Kotlin + Jetpack Compose; `crates/jni` (pendiente): puente JNI.
