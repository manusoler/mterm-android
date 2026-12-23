#!/usr/bin/env bash
# Publica una versión desde este equipo: prueba, compila, firma con la clave de .firma/
# y crea la versión en la forja con la APK y la lista de cambios.
#
#   scripts/publicar.sh clave     crea la clave de firma (una sola vez) y anota su huella
#   scripts/publicar.sh ensayo    prueba, compila y firma, sin etiquetar ni publicar
#   scripts/publicar.sh v0.2.0    publica la versión 0.2.0 (debe coincidir con versionName)
#
# Para publicar hace falta un token de la forja con permiso de escritura sobre el
# repositorio, en FORJA_TOKEN o en ~/.config/publicar/forja-token. Con ESPEJO_GITHUB_REPO
# (usuario/repositorio) y ESPEJO_GITHUB_TOKEN, la versión se repite en GitHub.
set -euo pipefail
cd "$(dirname "$0")/.."

# ── Lo propio de este proyecto ──────────────────────────────────────────────
APP="mterm-android"
APK_PUBLICADA="mterm-android.apk"
ALIAS="mterm"
SALIDA="android/build/publicar"
version() { sed -n 's/.*versionName = "\(.*\)".*/\1/p' android/app/build.gradle.kts | head -1; }
probar_y_compilar() {
    cargo test --workspace
    (cd android &&
     MTERM_KEYSTORE="$OLDPWD/.firma/$ALIAS.p12" MTERM_KEYSTORE_PASSWORD="$(cat "$OLDPWD/.firma/clave")" MTERM_KEY_ALIAS="$ALIAS" \
        ./gradlew --no-daemon testReleaseUnitTest assembleRelease)
    APK="android/app/build/outputs/apk/release/app-release.apk"
}
# ────────────────────────────────────────────────────────────────────────────

modo="${1:?Uso: scripts/publicar.sh clave | ensayo | vX.Y.Z}"
DEV="$HOME/.cache/mmusic-dev"
if [[ -z "${JAVA_HOME:-}" && -d "$DEV/jdk21" ]]; then export JAVA_HOME="$DEV/jdk21"; fi
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
sdk="${ANDROID_HOME:-$(cat local.properties android/local.properties 2>/dev/null | sed -n 's/^sdk\.dir=//p' | head -1 || true)}"
sdk="${sdk:-$DEV/sdk}"
export ANDROID_HOME="$sdk"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1)}"
apksigner="$(find "$sdk/build-tools" -maxdepth 2 -name apksigner | sort -V | tail -1)"
aapt2="$(dirname "$apksigner")/aapt2"

if [[ "$modo" == clave ]]; then
    if [[ -e ".firma/$ALIAS.p12" ]]; then
        echo "Ya existe .firma/$ALIAS.p12: no se toca."
    else
        (umask 077
         mkdir -p .firma
         python3 -c 'import secrets; print(secrets.token_hex(32))' > .firma/clave
         keytool -genkeypair -alias "$ALIAS" -keyalg RSA -keysize 3072 -validity 12000 -storetype PKCS12 \
             -keystore ".firma/$ALIAS.p12" -storepass:file .firma/clave -dname "CN=$APP")
    fi
    keytool -list -v -keystore ".firma/$ALIAS.p12" -storepass:file .firma/clave -alias "$ALIAS" |
        sed -n 's/^[[:space:]]*SHA256: //p' | head -1 | tr -d ':' | tr 'A-F' 'a-f' > scripts/firma.sha256
    echo "Huella de la clave (scripts/firma.sha256): $(cat scripts/firma.sha256)"
    echo "Guarda una copia de .firma/ en un sitio seguro: sin ella no se pueden publicar actualizaciones."
    exit 0
fi

[[ -e ".firma/$ALIAS.p12" && -e .firma/clave ]] || { echo "Falta la clave: scripts/publicar.sh clave" >&2; exit 1; }
v="$(version)"
if [[ "$modo" != ensayo ]]; then
    [[ "$modo" == "v$v" ]] || { echo "La etiqueta $modo no coincide con la versión $v del proyecto." >&2; exit 1; }
    [[ -z "$(git status --porcelain)" ]] || { echo "Hay cambios sin confirmar: haz commit antes de publicar." >&2; exit 1; }
    FORJA_TOKEN="${FORJA_TOKEN:-$(cat "$HOME/.config/publicar/forja-token" 2>/dev/null || true)}"
    [[ -n "$FORJA_TOKEN" ]] || { echo "Falta el token de la forja (FORJA_TOKEN o ~/.config/publicar/forja-token)." >&2; exit 1; }
    export FORJA_TOKEN
fi

probar_y_compilar
huella="$("$apksigner" verify --print-certs "$APK" | grep -i 'certificate SHA-256 digest' | head -1 | awk '{print $NF}')"
if [[ "$huella" != "$(tr -d '[:space:]' < scripts/firma.sha256)" ]]; then
    echo "La APK no va firmada con la clave de $APP (huella $huella)." >&2
    exit 1
fi
if "$aapt2" dump badging "$APK" | grep -q debuggable; then
    echo "La APK no debe ser depurable." >&2
    exit 1
fi
mkdir -p "$SALIDA"
cp "$APK" "$SALIDA/$APK_PUBLICADA"
echo "APK lista: $SALIDA/$APK_PUBLICADA ($(du -h "$SALIDA/$APK_PUBLICADA" | cut -f1)), firmada con la clave de $APP."
if [[ "$modo" == ensayo ]]; then
    echo "Ensayo correcto. No se ha etiquetado ni publicado nada."
    exit 0
fi

# Etiqueta y subida: la versión se publica sobre un commit que ya está en la forja.
etiqueta="$modo"
git rev-parse -q --verify "refs/tags/$etiqueta" > /dev/null || git tag "$etiqueta"
[[ "$(git rev-parse "$etiqueta^{commit}")" == "$(git rev-parse HEAD)" ]] || { echo "La etiqueta $etiqueta ya existe en otro commit." >&2; exit 1; }
git push -q origin HEAD "$etiqueta"

anterior="$(git describe --tags --abbrev=0 --match 'v*' "$etiqueta^" 2>/dev/null || true)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
if [[ -n "$anterior" ]]; then git log --reverse --format='%s' "$anterior..$etiqueta" > "$tmp/commits.txt"; else : > "$tmp/commits.txt"; fi
origen="$(git remote get-url origin)"; origen="${origen%.git}"
repo="$(basename "$(dirname "$origen")")/$(basename "$origen")"
base="$(dirname "$(dirname "$origen")")"

APP="$APP" APK="$SALIDA/$APK_PUBLICADA" ETIQUETA="$etiqueta" VERSION="$v" ANTERIOR="$anterior" TMP="$tmp" \
FORJA_API="${FORJA_API:-$base/api/v1}" REPO="$repo" COMMIT="$(git rev-parse HEAD)" python3 - <<'PY'
import hashlib, json, os, sys, urllib.error, urllib.request, uuid
from pathlib import Path

app, etiqueta, version = os.environ['APP'], os.environ['ETIQUETA'], os.environ['VERSION']
ruta = Path(os.environ['APK'])
apk, nombre = ruta.read_bytes(), ruta.name

# --- Lista de cambios -------------------------------------------------------
cambios = [l.strip() for l in (Path(os.environ['TMP']) / 'commits.txt').read_text(encoding='utf-8').splitlines() if l.strip()]
if os.environ['ANTERIOR']:
    partes = [f'### Cambios desde {os.environ["ANTERIOR"]}\n\n' + ('\n'.join('- ' + c for c in cambios) or 'Sin cambios registrados.')]
    aviso = 'Si ya tienes una versión publicada anterior, se instala encima y conserva tus datos.'
else:
    partes = ['Primera versión publicada.']
    aviso = ('Va firmada con la clave definitiva del proyecto. Si tenías instalada una APK compilada a mano, '
             'desinstálala antes: Android no la admite como actualización de una firmada con otra clave.')
partes.append(f'### Instalación\n\nDescarga **{nombre}** y ábrela en el móvil (Android 8.0 o posterior). {aviso}\n\n'
              f'SHA-256: `{hashlib.sha256(apk).hexdigest()}`')
notas = '\n\n'.join(partes) + '\n'
print(notas)

# --- Publicación ------------------------------------------------------------
def pedir(metodo, url, cabeceras, datos=None, tipo='application/json'):
    cuerpo = json.dumps(datos).encode() if tipo == 'application/json' and datos is not None else datos
    peticion = urllib.request.Request(url, data=cuerpo, method=metodo, headers={
        'User-Agent': 'publicar', 'Accept': 'application/json', **cabeceras,
        **({'Content-Type': tipo} if cuerpo is not None else {})})
    try:
        with urllib.request.urlopen(peticion, timeout=300) as respuesta:
            texto = respuesta.read()
            return respuesta.status, json.loads(texto) if texto else None
    except urllib.error.HTTPError as error:
        if error.code == 404 and metodo == 'GET':
            return 404, None
        sys.exit(f'{metodo} {url.split("?")[0]}: HTTP {error.code} {error.read()[:300]!r}')

def publicar(sitio, base, cabeceras, subir):
    """Crea la versión si no existe y le adjunta la APK si no la tiene (se puede repetir)."""
    estado, publicada = pedir('GET', f'{base}/releases/tags/{etiqueta}', cabeceras)
    if estado == 404:
        _, publicada = pedir('POST', f'{base}/releases', cabeceras, {
            'tag_name': etiqueta, 'target_commitish': os.environ['COMMIT'],
            'name': f'{app} {version}', 'body': notas})
    if any(a['name'] == nombre for a in publicada.get('assets') or []):
        print(f'{sitio}: la versión {etiqueta} ya tenía la APK.')
    else:
        subir(publicada)
        print(f'{sitio}: publicada la versión {etiqueta} con la APK.')

cabeceras_forja = {'Authorization': 'token ' + os.environ['FORJA_TOKEN']}
# Si la dirección del remoto redirige a otra, se usa la definitiva: una redirección
# convertiría las peticiones de escritura en lecturas.
forja = f'{os.environ["FORJA_API"].rstrip("/")}/repos/{os.environ["REPO"]}'
try:
    with urllib.request.urlopen(urllib.request.Request(forja, headers={'User-Agent': 'publicar', **cabeceras_forja}), timeout=60) as respuesta:
        forja = respuesta.geturl().rstrip('/')
except urllib.error.HTTPError as error:
    sys.exit(f'La forja no da acceso al repositorio ({forja}): HTTP {error.code}')
def subir_forja(v):
    limite = uuid.uuid4().hex
    cuerpo = (f'--{limite}\r\nContent-Disposition: form-data; name="attachment"; filename="{nombre}"\r\n'
              'Content-Type: application/vnd.android.package-archive\r\n\r\n').encode() + apk + f'\r\n--{limite}--\r\n'.encode()
    pedir('POST', f'{forja}/releases/{v["id"]}/assets?name={nombre}', cabeceras_forja, cuerpo,
          f'multipart/form-data; boundary={limite}')
publicar('Forja', forja, cabeceras_forja, subir_forja)

espejo, token = os.environ.get('ESPEJO_GITHUB_REPO', ''), os.environ.get('ESPEJO_GITHUB_TOKEN', '')
if espejo and token:
    cabeceras_gh = {'Authorization': 'Bearer ' + token, 'Accept': 'application/vnd.github+json',
                    'X-GitHub-Api-Version': '2022-11-28'}
    def subir_github(v):
        pedir('POST', f'https://uploads.github.com/repos/{espejo}/releases/{v["id"]}/assets?name={nombre}',
              cabeceras_gh, apk, 'application/vnd.android.package-archive')
    publicar('GitHub', f'https://api.github.com/repos/{espejo}', cabeceras_gh, subir_github)
else:
    print('GitHub: espejo sin configurar (ESPEJO_GITHUB_REPO y ESPEJO_GITHUB_TOKEN); se omite.')
PY
