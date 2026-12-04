# Entorno para compilar para Android. Uso: `source scripts/android-env.sh`
#
# Reutiliza el SDK que monta mmusic-android en ~/.cache/mmusic-dev (con su JDK 21,
# emulador y AVD); el NDK se le añadió para mterm-android. Para usar otro SDK,
# define ANDROID_HOME antes de cargar este fichero.
: "${ANDROID_HOME:=$HOME/.cache/mmusic-dev/sdk}"
: "${JAVA_HOME:=$HOME/.cache/mmusic-dev/jdk21}"
ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -1)}"
export ANDROID_HOME JAVA_HOME ANDROID_NDK_HOME
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$JAVA_HOME/bin:$PATH"
[ -d "$ANDROID_NDK_HOME" ] || echo "aviso: no hay NDK en $ANDROID_HOME/ndk (sdkmanager \"ndk;<versión>\")" >&2
