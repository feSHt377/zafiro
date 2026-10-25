# Dot-source this file before invoking the Gradle wrapper on Linux or macOS:
#
#     . ./scripts/dev-env.sh
#
# It reads java.home, sdk.dir and python.executable from local.properties and
# exports JAVA_HOME, ANDROID_HOME, GRADLE_USER_HOME and PATH for the current
# shell only. Proxy handling mirrors gradlew.bat: HTTP_PROXY / HTTPS_PROXY are
# forwarded to Gradle and pip unless ZAFIRO_NO_PROXY=1.

# Resolve the repository root when sourced from either bash or zsh.
if [ -n "${BASH_SOURCE:-}" ]; then
    zafiro_script="${BASH_SOURCE[0]}"
elif [ -n "${ZSH_VERSION:-}" ]; then
    eval 'zafiro_script="${(%):-%x}"'
else
    zafiro_script="$0"
fi
zafiro_root="$(cd "$(dirname "$zafiro_script")/.." && pwd)"
zafiro_properties="$zafiro_root/local.properties"

if [ ! -f "$zafiro_properties" ]; then
    echo "Create local.properties from local.properties.example first." >&2
    return 1 2>/dev/null || exit 1
fi

# Last match wins, matching the Properties file read order used by Gradle.
# Strip CR so a local.properties written on Windows still works under WSL.
zafiro_property() {
    sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" "$zafiro_properties" | tr -d '\r' | tail -n 1
}

zafiro_java_home="$(zafiro_property java.home)"
zafiro_sdk_dir="$(zafiro_property sdk.dir)"
zafiro_python="$(zafiro_property python.executable)"

for zafiro_key in java.home sdk.dir python.executable; do
    case "$zafiro_key" in
        java.home) zafiro_value="$zafiro_java_home" ;;
        sdk.dir) zafiro_value="$zafiro_sdk_dir" ;;
        *) zafiro_value="$zafiro_python" ;;
    esac
    if [ -z "$zafiro_value" ] || [ ! -e "$zafiro_value" ]; then
        echo "Set $zafiro_key to an existing path in local.properties (use forward slashes)." >&2
        return 1 2>/dev/null || exit 1
    fi
done

export JAVA_HOME="$zafiro_java_home"
export ANDROID_HOME="$zafiro_sdk_dir"
export GRADLE_USER_HOME="$zafiro_root/.tools/gradle"
export PYTHONUTF8=1
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$(dirname "$zafiro_python"):$PATH"

if [ "${ZAFIRO_NO_PROXY:-}" != "1" ]; then
    zafiro_proxy="${HTTPS_PROXY:-${https_proxy:-${HTTP_PROXY:-${http_proxy:-}}}}"
    if [ -n "$zafiro_proxy" ]; then
        zafiro_proxy_endpoint="${zafiro_proxy#*://}"
        zafiro_proxy_endpoint="${zafiro_proxy_endpoint%/}"
        zafiro_proxy_endpoint="${zafiro_proxy_endpoint##*@}"
        zafiro_proxy_host="${zafiro_proxy_endpoint%:*}"
        zafiro_proxy_port="${zafiro_proxy_endpoint##*:}"
        if [ -n "$zafiro_proxy_host" ] && [ "$zafiro_proxy_host" != "$zafiro_proxy_port" ]; then
            case "$zafiro_proxy" in
                socks*)
                    zafiro_proxy_args="-DsocksProxyHost=$zafiro_proxy_host -DsocksProxyPort=$zafiro_proxy_port"
                    ;;
                *)
                    zafiro_proxy_args="-Dhttp.proxyHost=$zafiro_proxy_host -Dhttp.proxyPort=$zafiro_proxy_port -Dhttps.proxyHost=$zafiro_proxy_host -Dhttps.proxyPort=$zafiro_proxy_port -Dhttp.nonProxyHosts=localhost"
                    ;;
            esac
            # Prepended: an explicit proxy already in GRADLE_OPTS still wins.
            export GRADLE_OPTS="$zafiro_proxy_args ${GRADLE_OPTS:-}"
            # pip (Chaquopy requirements) reads these; the JVM does not.
            export HTTP_PROXY="${HTTP_PROXY:-http://$zafiro_proxy_host:$zafiro_proxy_port}"
            export HTTPS_PROXY="${HTTPS_PROXY:-$HTTP_PROXY}"
            echo "Using proxy $zafiro_proxy_host:$zafiro_proxy_port for Gradle and pip."
        fi
    fi
fi

unset zafiro_script zafiro_root zafiro_properties zafiro_key zafiro_value
unset zafiro_proxy zafiro_proxy_endpoint zafiro_proxy_host zafiro_proxy_port zafiro_proxy_args
unset -f zafiro_property 2>/dev/null
echo 'Zafiro development environment loaded for this shell.'
