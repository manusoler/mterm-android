# 0001 — Solo sesiones remotas, sin terminal local

**Estado:** aceptada · 2026-12-04

**Contexto.** El objetivo es trabajar con los servidores propios desde el móvil.

**Decisión.** La app no abre shells locales ni empaqueta un entorno Linux. Solo se conecta por SSH: a
un daemon de mterm si el servidor lo tiene, o a un shell normal si no.

**Consecuencias.** APK pequeña, sin permisos de almacenamiento ni binarios ejecutables dentro, y sin
la complejidad de un entorno tipo Termux.
