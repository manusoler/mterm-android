# 0004 — Alta de la clave del móvil en servidores que solo admiten claves

**Estado:** aceptada · 2026-12-04

**Contexto.** Muchos servidores tienen la contraseña desactivada (`PasswordAuthentication no`): la
app no puede instalar su clave ella sola.

**Decisión.** La pantalla de la clave del dispositivo ofrece, además de "instalar con contraseña"
cuando se pueda:

1. **Copiar la línea** para `authorized_keys`.
2. **Copiar el comando** listo para pegar en una sesión ya abierta en el servidor (desde el PC):
   `mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo '<línea>' >> ~/.ssh/authorized_keys`.
3. **Compartir** (menú de compartir de Android): mandársela al PC por correo, KDE Connect, Telegram…
   Copiar en el móvil y pegar en el PC no funciona sin algo así en medio.
4. **Reutilizar el acceso de otro servidor**: si el móvil ya entra en A, puede añadir su clave en B
   ejecutando el comando desde A (útil para un bastión).

La línea lleva por defecto `no-agent-forwarding,no-X11-forwarding,no-port-forwarding`: el móvil solo
necesita shells y `mterm proxy`. Así, si alguien roba el móvil, esa clave no sirve como túnel.

**Descartadas.** Importar al móvil la clave privada del PC: la clave sale de la máquina donde se
generó y no se puede revocar solo el acceso del móvil. Certificados SSH con CA propia: buena opción
con muchos servidores y dispositivos, pero exige configurar `TrustedUserCAKeys` en cada servidor;
queda para más adelante.
