//! Lo que la interfaz necesita para pintar una pantalla, ya masticado.
//!
//! Por JNI conviene pasar pocos arrays planos y grandes, no miles de objetos:
//! una [`Snapshot`] lleva, por celda, el carácter, los colores ya resueltos a
//! ARGB según el tema y los atributos. Sale igual de una réplica del daemon
//! que del emulador local de un shell.

use protocol::replica::Replica;
use vt::{Attrs, Cell, CellFlags, Color, Modes, Style, Terminal};

pub type Rgb = [u8; 3];

/// Colores. El de serie es el tema oscuro de mterm-gui, para que una sesión
/// se vea igual en el PC y en el móvil.
#[derive(Clone)]
pub struct Theme {
    pub fg: Rgb,
    pub bg: Rgb,
    pub cursor: Rgb,
    pub palette: [Rgb; 256],
}

impl Default for Theme {
    fn default() -> Self {
        let ansi: [Rgb; 16] = [
            [0x1e, 0x1e, 0x2e],
            [0xe0, 0x6c, 0x75],
            [0x98, 0xc3, 0x79],
            [0xe5, 0xc0, 0x7b],
            [0x61, 0xaf, 0xef],
            [0xc6, 0x78, 0xdd],
            [0x56, 0xb6, 0xc2],
            [0xc8, 0xcc, 0xd4],
            [0x5c, 0x63, 0x70],
            [0xff, 0x7a, 0x85],
            [0xb5, 0xe8, 0x90],
            [0xff, 0xd6, 0x8a],
            [0x7c, 0xc4, 0xff],
            [0xde, 0x95, 0xf0],
            [0x6f, 0xd3, 0xdf],
            [0xff, 0xff, 0xff],
        ];
        let mut palette = [[0u8; 3]; 256];
        palette[..16].copy_from_slice(&ansi);
        let level = |v: usize| if v == 0 { 0 } else { (55 + v * 40) as u8 };
        for i in 0..216 {
            palette[16 + i] = [level(i / 36), level((i / 6) % 6), level(i % 6)];
        }
        for i in 0..24 {
            let g = (8 + i * 10) as u8;
            palette[232 + i] = [g, g, g];
        }
        Theme { fg: [0xd8, 0xd8, 0xd8], bg: [0x1e, 0x1e, 0x2e], cursor: [0xd8, 0xd8, 0xd8], palette }
    }
}

impl Theme {
    fn resolve(&self, c: Color, default: Rgb) -> Rgb {
        match c {
            Color::Default => default,
            Color::Indexed(i) => self.palette[i as usize],
            Color::Rgb(r, g, b) => [r, g, b],
        }
    }
}

fn argb([r, g, b]: Rgb) -> u32 {
    0xff00_0000 | (r as u32) << 16 | (g as u32) << 8 | b as u32
}

/// Atributos por celda, como bits para la interfaz.
pub mod attr {
    pub const BOLD: u16 = 1 << 0;
    pub const DIM: u16 = 1 << 1;
    pub const ITALIC: u16 = 1 << 2;
    pub const UNDERLINE: u16 = 1 << 3;
    pub const STRIKE: u16 = 1 << 4;
    /// La celda es la mitad izquierda de un carácter de doble ancho.
    pub const WIDE: u16 = 1 << 5;
}

/// Una pantalla lista para pintar, fila a fila (`índice = fila * cols + col`).
#[derive(Debug, Clone, PartialEq, Default)]
pub struct Snapshot {
    pub cols: u16,
    pub rows: u16,
    /// Punto de código; 0 en la mitad derecha de un carácter ancho (no se pinta).
    pub chars: Vec<u32>,
    pub fg: Vec<u32>,
    pub bg: Vec<u32>,
    pub attrs: Vec<u16>,
    /// `None` si el programa lo ocultó (o la vista está en el historial).
    pub cursor: Option<(u16, u16)>,
    pub title: Option<String>,
    /// Modos que cambian lo que manda el teclado (ver [`flag`]).
    pub flags: u32,
    /// Líneas que la vista está desplazada hacia el historial (0 = abajo).
    pub scroll_offset: u32,
    pub scrollback_len: u32,
    /// Por fila: continúa en la siguiente por autowrap (no hubo salto de línea
    /// real). Para copiar texto sin partir las líneas largas.
    pub wrapped: Vec<bool>,
}

/// Bits de [`Snapshot::flags`].
pub mod flag {
    /// DECCKM: las flechas mandan `ESC O A` en vez de `ESC [ A`.
    pub const CURSOR_KEYS_APP: u32 = 1 << 0;
    /// Lo pegado va entre `ESC[200~` y `ESC[201~`.
    pub const BRACKETED_PASTE: u32 = 1 << 1;
    pub const ALT_SCREEN: u32 = 1 << 2;
    /// El programa quiere eventos de ratón (la app los usa para el scroll con el dedo).
    pub const MOUSE: u32 = 1 << 3;
    /// Ratón con codificación SGR.
    pub const MOUSE_SGR: u32 = 1 << 4;
}

fn flags_of(modes: Modes, alt: bool, mouse: vt::MouseMode) -> u32 {
    let mut f = 0;
    if modes.contains(Modes::CURSOR_KEYS_APP) {
        f |= flag::CURSOR_KEYS_APP;
    }
    if modes.contains(Modes::BRACKETED_PASTE) {
        f |= flag::BRACKETED_PASTE;
    }
    if modes.contains(Modes::MOUSE_SGR) {
        f |= flag::MOUSE_SGR;
    }
    if alt {
        f |= flag::ALT_SCREEN;
    }
    if mouse != vt::MouseMode::None {
        f |= flag::MOUSE;
    }
    f
}

impl Snapshot {
    fn build<'a>(theme: &Theme, cols: u16, rows: u16, row: impl Fn(usize) -> Option<&'a [Cell]>, style: impl Fn(&Cell) -> Style) -> Snapshot {
        let n = cols as usize * rows as usize;
        let mut s = Snapshot { cols, rows, chars: vec![b' ' as u32; n], fg: vec![argb(theme.fg); n], bg: vec![argb(theme.bg); n], attrs: vec![0; n], ..Default::default() };
        for r in 0..rows as usize {
            let Some(cells) = row(r) else { continue };
            for (c, cell) in cells.iter().take(cols as usize).enumerate() {
                let i = r * cols as usize + c;
                let st = style(cell);
                let (mut fg, mut bg) = (theme.resolve(st.fg, theme.fg), theme.resolve(st.bg, theme.bg));
                if st.attrs.contains(Attrs::INVERSE) {
                    std::mem::swap(&mut fg, &mut bg);
                }
                if st.attrs.contains(Attrs::HIDDEN) {
                    fg = bg;
                }
                s.fg[i] = argb(fg);
                s.bg[i] = argb(bg);
                s.chars[i] = if cell.flags.intersects(CellFlags::WIDE_SPACER | CellFlags::WIDE_PADDING) { 0 } else { cell.ch as u32 };
                let mut a = 0;
                for (from, to) in [(Attrs::BOLD, attr::BOLD), (Attrs::DIM, attr::DIM), (Attrs::ITALIC, attr::ITALIC), (Attrs::STRIKETHROUGH, attr::STRIKE)] {
                    if st.attrs.contains(from) {
                        a |= to;
                    }
                }
                if st.underline != vt::Underline::None {
                    a |= attr::UNDERLINE;
                }
                if cell.flags.contains(CellFlags::WIDE) {
                    a |= attr::WIDE;
                }
                s.attrs[i] = a;
            }
        }
        s
    }

    /// De la réplica de un pane de una sesión de mterm.
    pub fn from_replica(theme: &Theme, r: &Replica) -> Snapshot {
        let mut s = Self::build(theme, r.cols, r.rows, |i| r.lines.get(i).map(|l| l.cells.as_slice()), |c| r.style(c));
        s.wrapped = (0..r.rows as usize).map(|i| r.lines.get(i).is_some_and(|l| l.wrapped)).collect();
        let visible = r.modes.is_some_and(|m| m.contains(Modes::CURSOR_VISIBLE)) && r.scroll_offset == 0;
        s.cursor = visible.then_some((r.cursor.row as u16, r.cursor.col as u16));
        s.title = r.title.clone();
        s.flags = flags_of(r.modes.unwrap_or(Modes::empty()), r.alt_screen, r.mouse);
        s.scroll_offset = r.scroll_offset;
        s.scrollback_len = r.scrollback_len;
        s
    }

    /// Del emulador local de un shell sin mterm.
    pub fn from_terminal(theme: &Theme, t: &Terminal) -> Snapshot {
        Self::from_terminal_scrolled(theme, t, 0)
    }

    /// Como [`Snapshot::from_terminal`], pero `offset` filas hacia atrás en el historial
    /// (recortado a lo que hay; en la pantalla alternativa no hay historial).
    pub fn from_terminal_scrolled(theme: &Theme, t: &Terminal, offset: usize) -> Snapshot {
        let g = t.grid();
        let sb = t.scrollback();
        let offset = if t.is_alt_screen() { 0 } else { offset.min(sb.len()) };
        // Las filas que se ven: primero las `offset` más recientes del historial, luego la
        // pantalla. Las del historial pueden venir descomprimidas: se guardan aquí.
        let old: Vec<_> = (0..offset.min(g.lines)).map(|r| sb.get(offset - 1 - r)).collect();
        let row = |r: usize| -> Option<&vt::grid::Row> {
            if r < old.len() { old[r].as_deref() } else { g.rows.get(r - offset) }
        };
        let mut s = Self::build(theme, g.cols as u16, g.lines as u16, |i| row(i).map(|r| r.cells.as_slice()), |c| *t.styles().get(c.style));
        s.wrapped = (0..g.lines).map(|i| row(i).is_some_and(|r| r.wrapped)).collect();
        let cur = t.cursor();
        let visible = t.modes().contains(Modes::CURSOR_VISIBLE) && offset == 0;
        s.cursor = visible.then_some((cur.row as u16, cur.col as u16));
        // Recortado: el título lo pone el servidor sin tope y la foto se hace en cada fotograma.
        s.title = Some(crate::daemon::clip(t.title())).filter(|t| !t.is_empty());
        s.flags = flags_of(t.modes(), t.is_alt_screen(), t.mouse_mode());
        s.scroll_offset = offset as u32;
        s.scrollback_len = sb.len() as u32;
        s
    }

    /// Todo el texto de la pantalla (copiar, accesibilidad): una línea por línea
    /// real, sin partir las que la terminal envolvió por ser más largas que el ancho.
    pub fn text(&self) -> String {
        let mut out = String::new();
        for r in 0..self.rows {
            if self.wrapped.get(r as usize).copied().unwrap_or(false) {
                // Continúa en la siguiente: entera, con sus espacios del final.
                let start = r as usize * self.cols as usize;
                out.extend(self.chars[start..start + self.cols as usize].iter().filter(|&&c| c != 0).filter_map(|&c| char::from_u32(c)));
            } else {
                out.push_str(&self.row_text(r));
                out.push('\n');
            }
        }
        out.trim_end().to_string()
    }

    /// Texto de una fila (tests, accesibilidad, copiar).
    pub fn row_text(&self, row: u16) -> String {
        let start = row as usize * self.cols as usize;
        let text: String = self.chars[start..start + self.cols as usize].iter().filter(|&&c| c != 0).filter_map(|&c| char::from_u32(c)).collect();
        text.trim_end().to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn colores_inverso_y_anchos() {
        let mut t = Terminal::new(6, 2);
        // Rojo (índice 1), luego vídeo inverso, luego un carácter de doble ancho.
        t.feed("\x1b[31mA\x1b[0;7mB\x1b[0m界\r\nhola".as_bytes());
        let theme = Theme::default();
        let s = Snapshot::from_terminal(&theme, &t);
        assert_eq!((s.cols, s.rows), (6, 2));
        assert_eq!(s.row_text(0), "AB界");
        assert_eq!(s.row_text(1), "hola");
        assert_eq!(s.fg[0], argb(theme.palette[1]));
        assert_eq!((s.fg[1], s.bg[1]), (argb(theme.bg), argb(theme.fg)));
        assert_eq!((s.attrs[2] & attr::WIDE, s.chars[3]), (attr::WIDE, 0));
        assert_eq!(s.cursor, Some((1, 4)));
        assert_eq!(s.text(), "AB界\nhola");
        t.feed(b"\x1b[?1h\x1b[?2004h");
        let s = Snapshot::from_terminal(&theme, &t);
        assert_eq!(s.flags, flag::CURSOR_KEYS_APP | flag::BRACKETED_PASTE);
    }

    #[test]
    fn copiar_no_parte_las_lineas_largas() {
        let mut t = Terminal::new(6, 4);
        // Una línea de 9 caracteres en 6 columnas, un salto de verdad y otra corta.
        t.feed(b"abc ef ghi\r\nxy");
        let s = Snapshot::from_terminal(&Theme::default(), &t);
        assert_eq!((s.row_text(0), s.row_text(1)), ("abc ef".to_string(), " ghi".to_string()));
        assert_eq!(s.text(), "abc ef ghi\nxy");
    }

    #[test]
    fn historial_del_shell() {
        let mut t = Terminal::new(4, 3);
        for i in 1..=6 {
            t.feed(format!("l{i}\r\n").as_bytes());
        }
        // Pantalla: l5, l6 y la línea vacía del cursor; historial: l1..l4.
        let theme = Theme::default();
        let s = Snapshot::from_terminal_scrolled(&theme, &t, 0);
        assert_eq!((s.row_text(0), s.scroll_offset, s.scrollback_len), ("l5".to_string(), 0, 4));
        assert!(s.cursor.is_some());
        let s = Snapshot::from_terminal_scrolled(&theme, &t, 2);
        assert_eq!((s.row_text(0), s.row_text(1), s.row_text(2)), ("l3".to_string(), "l4".to_string(), "l5".to_string()));
        assert_eq!(s.cursor, None);
        // Más allá del principio: se queda en la primera línea del historial.
        let s = Snapshot::from_terminal_scrolled(&theme, &t, 99);
        assert_eq!((s.row_text(0), s.scroll_offset), ("l1".to_string(), 4));
        // En la pantalla alternativa no hay historial.
        t.feed(b"\x1b[?1049h");
        assert_eq!(Snapshot::from_terminal_scrolled(&theme, &t, 2).scroll_offset, 0);
    }
}
