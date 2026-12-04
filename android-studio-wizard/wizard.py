#!/usr/bin/env python3
"""
wizard.py - scaffold an Android Studio project linked against a DefraDB .aar.

Takes no arguments. Run it and it looks for config.ini in the current folder,
then next to this script (config.example.ini shows the format). If found, those
values are used, though you are still asked where to create the project
(PROJECT_DIRECTORY is the default answer) and which MainActivity to start
from (TEMPLATE is the default answer); otherwise you are prompted for each
value and offered to save them to config.ini. Works on Windows, macOS and Linux
with Python 3.8+ and no third-party packages.

Finding the .aar:
  The wizard first looks for the SDK's own build output,
  ../build/outputs/aar/defradb-release.aar, and offers to use it. If there is
  none (or you decline it) it offers to run ../build.sh --android to build one,
  first checking the build prerequisites and listing any that are missing.
  build.sh's Android build needs a Linux or macOS host, so elsewhere the build
  isn't offered. Otherwise it uses DEFRA_AAR_PATH, or asks for a path.

Required config keys:
  PACKAGE_NAME        Java package / applicationId, e.g. com.example.defraapp
  APP_NAME            app and Gradle project name, e.g. DefraApp
  PROJECT_DIRECTORY   where to create the Android Studio project

Optional config keys:
  DEFRA_AAR_PATH      path to a DefraDB .aar to use instead of a built one
  DEFRA_RS_DIR        defradb.rs checkout to build from (asked for if needed)
  ANDROID_SDK_PATH    Android SDK location (default: auto-detect)
  GRADLE_VERSION      Gradle wrapper version (default: 8.11.1)
  AGP_VERSION         Android Gradle Plugin version (default: 8.7.3)
  COMPILE_SDK         compileSdk / targetSdk (default: 35)
  MIN_SDK             minSdk (default: the minSdk the .aar declares, else 21)
  TEMPLATE            the MainActivity to generate (default: node)
                        node   starts a DefraDB node, adds a collection and a
                               document, and shows the result of a query
                        blank  an empty activity, with the .aar linked

Relative paths in a config file are resolved against the config file's folder.
"""

import configparser
import hashlib
import io
import os
import platform
import re
import shutil
import stat
import subprocess
import sys
import urllib.request
import zipfile
from datetime import datetime
from pathlib import Path

CONFIG_NAME = "config.ini"

# The SDK checkout this wizard ships in, its build script and the AAR it makes.
SDK_ROOT = Path(__file__).resolve().parent.parent
BUILD_SCRIPT = SDK_ROOT / "build.sh"
BUILT_AAR = SDK_ROOT / "build" / "outputs" / "aar" / "defradb-release.aar"

REQUIRED = {
    "PACKAGE_NAME": "Java package name (e.g. com.example.defraapp)",
    "APP_NAME": "App name (e.g. DefraApp)",
    "PROJECT_DIRECTORY": "Directory to create the Android Studio project in",
}
OPTIONAL_DEFAULTS = {
    "DEFRA_AAR_PATH": "",
    "DEFRA_RS_DIR": "",
    "ANDROID_SDK_PATH": "",
    "GRADLE_VERSION": "8.11.1",
    "AGP_VERSION": "8.7.3",
    "COMPILE_SDK": "35",
    "MIN_SDK": "",
    "TEMPLATE": "node",
}

# The MainActivity templates: name -> what the generated activity does.
TEMPLATES = {
    "node": "starts a DefraDB node, adds a collection and a document, and shows a query",
    "blank": "an empty activity, with the DefraDB .aar linked",
}

JAVA_KEYWORDS = {
    "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char",
    "class", "const", "continue", "default", "do", "double", "else", "enum",
    "extends", "final", "finally", "float", "for", "goto", "if", "implements",
    "import", "instanceof", "int", "interface", "long", "native", "new",
    "package", "private", "protected", "public", "return", "short", "static",
    "strictfp", "super", "switch", "synchronized", "this", "throw", "throws",
    "transient", "try", "void", "volatile", "while", "true", "false", "null",
    "var", "record", "yield", "sealed", "permits",
}

WRAPPER_BASE = "https://raw.githubusercontent.com/gradle/gradle/v{ver}/"
WRAPPER_FILES = ["gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar"]
# Gradle's published SHA-256 checksums for the wrapper jar and the distribution.
GRADLE_SHA256 = "https://services.gradle.org/distributions/gradle-{ver}-{kind}.sha256"

# The ABIs an app needs: x86_64 for the emulator, arm64-v8a for devices.
NEEDED_ABIS = {"x86_64": "the emulator", "arm64-v8a": "real devices"}


class ConfigError(Exception):
    """A value is missing or malformed. The message is shown to the user."""


# ====================================================================== validation
# Each validator takes the raw string and a base dir for relative paths, and
# returns the cleaned value or raises ConfigError with a helpful message.

def _resolve(raw, base: Path) -> Path:
    p = Path(os.path.expandvars(os.path.expanduser(raw)))
    return (p if p.is_absolute() else base / p).resolve()


def _shown(raw, base: Path) -> str:
    """A path for error messages: as entered, plus the folder a relative one was resolved from."""
    p = Path(os.path.expandvars(os.path.expanduser(raw)))
    return f"'{raw}'" if p.is_absolute() else f"'{raw}' (resolved from {base})"


def v_aar(raw, base):
    if not raw:
        raise ConfigError("DEFRA_AAR_PATH is empty. Give the path to the DefraDB .aar file.")
    p = _resolve(raw, base)
    if not p.exists():
        raise ConfigError(f"DEFRA_AAR_PATH: no file at {_shown(raw, base)}. "
                          "Check the path and spelling.")
    if p.is_dir():
        raise ConfigError(f"DEFRA_AAR_PATH: {_shown(raw, base)} is a folder. "
                          "Point it at the .aar file itself.")
    if p.suffix.lower() != ".aar":
        raise ConfigError(f"DEFRA_AAR_PATH: '{p.name}' doesn't end in .aar. "
                          "Use the Android library archive, not a .jar or .so.")
    try:
        with zipfile.ZipFile(p) as z:
            names = z.namelist()
    except zipfile.BadZipFile:
        raise ConfigError(f"DEFRA_AAR_PATH: '{p.name}' isn't a valid .aar (it isn't a zip "
                          "archive). The file may be corrupt or incompletely downloaded.")
    if "AndroidManifest.xml" not in names:
        raise ConfigError(f"DEFRA_AAR_PATH: '{p.name}' has no AndroidManifest.xml, so it "
                          "isn't an Android library archive.")
    return p


def v_aar_optional(raw, base):
    return v_aar(raw, base) if raw else None  # None: find or build one later


def v_defra_rs(raw, base):
    if not raw:
        return None
    p = _resolve(raw, base)
    if not (p / "crates" / "entry-points" / "ffi" / "cbindgen.toml").is_file():
        raise ConfigError(f"DEFRA_RS_DIR: {_shown(raw, base)} isn't a defradb.rs checkout (no "
                          "crates/entry-points/ffi/cbindgen.toml).")
    return p


def v_package(raw, base=None):
    if not raw:
        raise ConfigError("PACKAGE_NAME is empty. Use reverse-domain form, e.g. com.example.defraapp.")
    parts = raw.split(".")
    if len(parts) < 2:
        raise ConfigError(f"PACKAGE_NAME '{raw}' needs at least two segments separated by dots, "
                          "e.g. com.example.defraapp (Android requires this).")
    for seg in parts:
        if seg == "":
            raise ConfigError(f"PACKAGE_NAME '{raw}' has an empty segment (check for '..' or a "
                              "leading/trailing dot).")
        if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*", seg):
            raise ConfigError(f"PACKAGE_NAME segment '{seg}' is invalid: each segment must start "
                              "with a letter and contain only letters, digits and underscores.")
        if seg in JAVA_KEYWORDS:
            raise ConfigError(f"PACKAGE_NAME segment '{seg}' is a reserved Java keyword. "
                              f"Try something like '{seg}app'.")
    return raw


def v_app_name(raw, base=None):
    if not raw:
        raise ConfigError("APP_NAME is empty.")
    if len(raw) > 50:
        raise ConfigError(f"APP_NAME is {len(raw)} characters; keep it to 50 or fewer.")
    bad = sorted(set(re.findall(r'[/\\:<>"?*|&\'`$]', raw)))
    if bad:
        raise ConfigError(f"APP_NAME '{raw}' contains characters Gradle or Android can't use: "
                          f"{' '.join(bad)}. Stick to letters, digits, spaces, '-' and '_'.")
    if raw != raw.strip() or raw.startswith("."):
        raise ConfigError(f"APP_NAME '{raw}' can't start with a dot or have leading/trailing spaces.")
    return raw


def v_project_dir(raw, base):
    if not raw:
        raise ConfigError("PROJECT_DIRECTORY is empty. Give the folder to create the project in.")
    p = _resolve(raw, base)
    if p.exists() and not p.is_dir():
        raise ConfigError(f"PROJECT_DIRECTORY: {_shown(raw, base)} exists and is a file, not a folder.")
    if p.is_dir() and any(p.iterdir()):
        raise ConfigError(f"PROJECT_DIRECTORY: {_shown(raw, base)} already exists and isn't empty. Choose a new "
                          "folder, or delete/empty this one first.")
    # Find the nearest existing ancestor and make sure we can write there.
    anc = p
    while not anc.exists():
        anc = anc.parent
    if not os.access(anc, os.W_OK):
        raise ConfigError(f"PROJECT_DIRECTORY: no write permission in '{anc}'.")
    return p


def v_sdk(raw, base):
    if not raw:
        return None  # auto-detect later
    p = _resolve(raw, base)
    if not p.is_dir():
        raise ConfigError(f"ANDROID_SDK_PATH: {_shown(raw, base)} is not a folder.")
    if not (p / "platforms").is_dir() and not (p / "platform-tools").is_dir():
        raise ConfigError(f"ANDROID_SDK_PATH: {_shown(raw, base)} doesn't look like an Android SDK (no "
                          "'platforms' or 'platform-tools' folder). In Android Studio, see "
                          "Settings > Languages & Frameworks > Android SDK for the right path.")
    return p


def _v_version(key):
    def v(raw, base=None):
        if not re.fullmatch(r"\d+\.\d+(\.\d+)?(-[A-Za-z0-9.]+)?", raw):
            raise ConfigError(f"{key} '{raw}' isn't a version number like 8.11.1.")
        return raw
    return v


def _v_int(key, lo, hi):
    def v(raw, base=None):
        try:
            n = int(raw)
        except ValueError:
            raise ConfigError(f"{key} '{raw}' must be a whole number (an Android API level, e.g. {lo + 5}).")
        if not lo <= n <= hi:
            raise ConfigError(f"{key} {n} is outside the sensible range {lo}-{hi}.")
        return n
    return v


def v_template(raw, base=None):
    name = raw.strip().lower()
    if name not in TEMPLATES:
        raise ConfigError(f"TEMPLATE '{raw}' isn't one of: {', '.join(TEMPLATES)}.")
    return name


VALIDATORS = {
    "DEFRA_AAR_PATH": v_aar_optional,
    "DEFRA_RS_DIR": v_defra_rs,
    "PACKAGE_NAME": v_package,
    "APP_NAME": v_app_name,
    "PROJECT_DIRECTORY": v_project_dir,
    "ANDROID_SDK_PATH": v_sdk,
    "GRADLE_VERSION": _v_version("GRADLE_VERSION"),
    "AGP_VERSION": _v_version("AGP_VERSION"),
    "COMPILE_SDK": _v_int("COMPILE_SDK", 21, 99),
    # Blank: use the minSdk the .aar declares (see resolve_min_sdk).
    "MIN_SDK": lambda raw, base=None: _v_int("MIN_SDK", 16, 99)(raw) if raw else None,
    "TEMPLATE": v_template,
}


def cross_checks(cfg):
    if cfg["MIN_SDK"] is not None and cfg["MIN_SDK"] > cfg["COMPILE_SDK"]:
        raise ConfigError(f"MIN_SDK ({cfg['MIN_SDK']}) can't be higher than "
                          f"COMPILE_SDK ({cfg['COMPILE_SDK']}).")


# ====================================================================== config I/O

def _unquote(s):
    s = s.strip()
    if len(s) >= 2 and s[0] == s[-1] and s[0] in "\"'":
        s = s[1:-1]
    return s


def read_config(path: Path):
    """Read KEY=VALUE pairs. A [section] header is optional; keys are case-insensitive."""
    try:
        text = path.read_text(encoding="utf-8-sig")
    except OSError as e:
        raise ConfigError(f"Couldn't read {path}: {e.strerror}.")
    if not re.search(r"^\s*\[", text, re.M):
        text = "[config]\n" + text
    cp = configparser.ConfigParser(interpolation=None, inline_comment_prefixes=("#", ";"))
    cp.optionxform = str.upper
    try:
        cp.read_string(text, source=str(path))
    except configparser.Error as e:
        msg = str(e).splitlines()[0]
        raise ConfigError(f"{path.name} isn't valid INI syntax ({msg}). Each setting should be "
                          "on its own line as KEY = value.")
    raw = {}
    for section in cp.sections():
        for k, v in cp.items(section):
            raw[k] = _unquote(v)
    return raw


def write_config(path: Path, values):
    lines = ["# DefraDB Android project settings", "[defra]"]
    for k in list(REQUIRED) + list(OPTIONAL_DEFAULTS):
        if values.get(k, "") != "":
            lines.append(f"{k} = {values[k]}")
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def validate_all(raw, base: Path, skip=()):
    """Validate every value, collecting all errors so the user can fix them in one go.
    Keys in skip are left out, to be asked for afterwards."""
    errors, cfg = [], {}
    missing = [k for k in REQUIRED if raw.get(k, "") == "" and k not in skip]
    for k in missing:
        errors.append(f"{k} is missing. Expected: {REQUIRED[k]}.")
    for k in REQUIRED:
        if k in missing or k in skip:
            continue
        try:
            cfg[k] = VALIDATORS[k](raw[k], base)
        except ConfigError as e:
            errors.append(str(e))
    for k, default in OPTIONAL_DEFAULTS.items():
        try:
            cfg[k] = VALIDATORS[k](raw.get(k, "") or default, base)
        except ConfigError as e:
            errors.append(str(e))
    if not errors:
        try:
            cross_checks(cfg)
        except ConfigError as e:
            errors.append(str(e))
    return cfg, errors


def interactive() -> bool:
    """Whether someone can answer questions on stdin."""
    if sys.stdin is None or not sys.stdin.isatty():
        return False
    if os.name == "nt":  # On Windows isatty() is also true for NUL; only a console counts.
        import ctypes
        import msvcrt
        mode = ctypes.c_uint32()
        handle = msvcrt.get_osfhandle(sys.stdin.fileno())
        return bool(ctypes.windll.kernel32.GetConsoleMode(handle, ctypes.byref(mode)))
    return True


def ask_value(key, label, default=None):
    """Ask for one value, re-asking until it validates. Returns (raw, validated)."""
    while True:
        ans = input(f"{label}{f' [{default}]' if default else ''}: ").strip()
        ans = _unquote(ans) or (default or "")
        try:
            return ans, VALIDATORS[key](ans, Path.cwd())
        except ConfigError as e:
            print(f"  Error: {e}\n")


def ask_yes_no(question, default=True):
    ans = input(f"{question} [{'Y/n' if default else 'y/N'}]: ").strip().lower()
    return default if ans == "" else ans in ("y", "yes")


def ask_template(default="node"):
    """Ask which MainActivity to generate, by number or name."""
    names = list(TEMPLATES)
    print("\nWhich MainActivity should the project start with?")
    for i, name in enumerate(names, 1):
        print(f"  {i}. {name:<6} {TEMPLATES[name]}")
    default_no = names.index(default) + 1
    while True:
        ans = input(f"Choose 1-{len(names)} [{default_no}]: ").strip()
        if ans == "":
            return default
        if ans.isdigit() and 1 <= int(ans) <= len(names):
            return names[int(ans) - 1]
        try:
            return v_template(ans)
        except ConfigError:
            print(f"  Error: enter a number from 1 to {len(names)}, or one of: "
                  f"{', '.join(names)}.\n")


def prompt_values():
    """Ask for each required value, re-asking until it validates."""
    if not interactive():
        raise ConfigError("No config.ini found and input isn't interactive, so I can't ask "
                          "for values. Copy config.example.ini to config.ini next to this "
                          "script or in the current folder, and edit it.")
    print("No config file found - please enter the project settings.\n")
    raw, cfg = {}, {}
    defaults = {"APP_NAME": "DefraApp", "PACKAGE_NAME": "com.example.defraapp"}
    for key, label in REQUIRED.items():
        if key == "PROJECT_DIRECTORY" and "APP_NAME" in raw:
            defaults[key] = str(Path.cwd() / raw["APP_NAME"].replace(" ", ""))
        ans, cfg[key] = ask_value(key, label, defaults.get(key))
        raw[key] = str(cfg[key]) if key == "PROJECT_DIRECTORY" else ans
    raw["TEMPLATE"] = ask_template()
    return raw


# ====================================================================== finding the .aar

_PREFLIGHT = r'''
miss() { printf 'MISSING|%s\n' "$1"; }
jh="${JAVA_HOME:-}"
if [ -z "$jh" ] && [ "$(uname -s)" = Darwin ]; then jh="$(/usr/libexec/java_home 2>/dev/null)"; fi
if [ -z "$jh" ]; then
    miss "JAVA_HOME is not set: point it at a JDK 17."
elif [ ! -f "$jh/include/jni.h" ]; then
    miss "JAVA_HOME ($jh) is not a full JDK (no include/jni.h): point it at a JDK 17."
else
    v="$("$jh/bin/java" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1)"
    if [ -n "$v" ] && { [ "$v" -lt 11 ] || [ "$v" -ge 21 ]; }; then
        miss "JAVA_HOME ($jh) is JDK $v, but the Gradle 8.3 build needs JDK 11-20: point it at a JDK 17."
    fi
fi
if [ -z "${ANDROID_NDK:-}" ]; then
    miss "ANDROID_NDK is not set: point it at an Android NDK, e.g. \$ANDROID_HOME/ndk/<version>."
elif [ ! -d "$ANDROID_NDK/toolchains/llvm/prebuilt" ]; then
    miss "ANDROID_NDK ($ANDROID_NDK) is not an Android NDK (no toolchains/llvm/prebuilt)."
fi
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$sdk" ] && [ -f local.properties ]; then sdk="$(sed -n 's/^sdk\.dir=//p' local.properties)"; fi
if [ -z "$sdk" ]; then
    miss "Android SDK not found: set ANDROID_HOME to it."
elif [ ! -d "$sdk/platforms/android-34" ]; then
    miss "Android SDK ($sdk) has no API 34 platform: sdkmanager \"platforms;android-34\"."
fi
command -v cargo >/dev/null || miss "cargo not on PATH: install Rust with rustup (https://rustup.rs)."
command -v rustup >/dev/null || miss "rustup not on PATH: install Rust with rustup (https://rustup.rs)."
command -v cbindgen >/dev/null || miss "cbindgen not on PATH: cargo install cbindgen"
if [ "$(uname -s)" = Darwin ]; then
    command -v protoc >/dev/null || miss "protoc not on PATH: brew install protobuf"
else
    command -v protoc >/dev/null || miss "protoc not on PATH: sudo apt install protobuf-compiler"
    if ! command -v pkg-config >/dev/null; then
        miss "pkg-config not on PATH: sudo apt install pkg-config libssl-dev libdbus-1-dev"
    else
        pkg-config --exists openssl || miss "OpenSSL headers missing: sudo apt install libssl-dev"
        pkg-config --exists dbus-1 || miss "D-Bus headers missing: sudo apt install libdbus-1-dev"
    fi
fi
echo PREFLIGHT_DONE
'''


def _preflight(cmd):
    """Run _PREFLIGHT with cmd (a bash that evals stdin). None if it couldn't run, else problems."""
    # Bytes, not text, so the script's newlines reach bash unchanged.
    r = subprocess.run(cmd, input=_PREFLIGHT.encode(), cwd=SDK_ROOT,
                       stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    out = r.stdout.decode("utf-8", errors="replace")
    if "PREFLIGHT_DONE" not in out:
        return None
    return [l.split("|", 1)[1].strip() for l in out.splitlines() if l.startswith("MISSING|")]


def _not_ready(problems):
    lines = "\n".join(f"  - {p}" for p in problems)
    return ConfigError("can't build the AAR yet. These build prerequisites are missing:\n"
                       f"{lines}\nSee DEVELOPMENT.md. Fix these and run again, or set "
                       "DEFRA_AAR_PATH to an AAR built elsewhere.")


def build_command(defra_dir):
    """The command that runs build.sh --android, after checking its prerequisites."""
    bash = shutil.which("bash")
    if not bash:
        raise ConfigError("bash isn't on PATH, so build.sh can't run.")
    problems = _preflight([bash, "-c", 'eval "$(cat)"'])
    if problems is None:
        raise ConfigError("couldn't run bash to check the build prerequisites.")
    if problems:
        raise _not_ready(problems)
    return [bash, str(BUILD_SCRIPT), "--defra-dir", str(defra_dir), "--android"]


def build_aar(cfg):
    defra_dir = cfg.get("DEFRA_RS_DIR")
    while not defra_dir:
        _, defra_dir = ask_value("DEFRA_RS_DIR", "Path to your defradb.rs checkout")
        if not defra_dir:
            print("  Error: a defradb.rs checkout is required to build the AAR.\n")
    cfg["DEFRA_RS_DIR"] = defra_dir
    cmd = build_command(defra_dir)
    print(f"\nBuilding the AAR (the first build takes a while):\n$ {' '.join(cmd)}\n", flush=True)
    rc = subprocess.run(cmd, cwd=SDK_ROOT).returncode
    if rc != 0:
        raise ConfigError(f"build.sh failed (exit code {rc}); see its output above.")
    if not BUILT_AAR.is_file():
        raise ConfigError(f"build.sh finished but {BUILT_AAR} wasn't created.")
    return v_aar(str(BUILT_AAR), SDK_ROOT)


def choose_aar(cfg):
    """Offer the SDK's built AAR, else offer to build one, else use DEFRA_AAR_PATH or ask."""
    configured = cfg.get("DEFRA_AAR_PATH")
    can_ask = interactive()
    # build.sh's Android build supports only Linux and macOS hosts.
    can_build = BUILD_SCRIPT.is_file() and platform.system() in ("Linux", "Darwin")
    instead = f" instead of DEFRA_AAR_PATH ({configured})" if configured else ""

    built = None
    if BUILT_AAR.is_file():
        try:
            built = v_aar(str(BUILT_AAR), SDK_ROOT)
        except ConfigError as e:
            print(f"\n  ! Ignoring the AAR in the build folder: {e}")

    if built:
        when = datetime.fromtimestamp(built.stat().st_mtime).strftime("%Y-%m-%d %H:%M")
        print(f"\nFound a built AAR: {built} (built {when})")
        if not can_ask:
            return configured or built
        if ask_yes_no(f"Use it{instead}?"):
            return built
        if can_build and ask_yes_no("Rebuild it now with build.sh?", default=False):
            return build_aar(cfg)
    elif not can_build and can_ask and BUILD_SCRIPT.is_file():
        print(f"\nNo AAR found in {BUILT_AAR.parent}. Building one needs a Linux or macOS "
              "host, so it can't be built here.")
    elif can_build and can_ask:
        print(f"\nNo AAR found in {BUILT_AAR.parent}.")
        if ask_yes_no(f"Build one now with build.sh --android{instead}?", default=not configured):
            return build_aar(cfg)

    if configured:
        print(f"Using DEFRA_AAR_PATH = {configured}")
        return configured
    if not can_ask:
        raise ConfigError("no .aar to link. Set DEFRA_AAR_PATH in config.ini, or build one with "
                          "../build.sh --defra-dir <defradb.rs> --android.")
    _, aar = ask_value("DEFRA_AAR_PATH", "Path to the DefraDB .aar file")
    return aar


# ====================================================================== helpers

def write(path: Path, text: str):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text.lstrip("\n"), encoding="utf-8", newline="\n")


def detect_sdk_dir():
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        v = os.environ.get(var)
        if v and Path(v).is_dir():
            return Path(v)
    home, system = Path.home(), platform.system()
    if system == "Windows":
        cand = Path(os.environ.get("LOCALAPPDATA", home / "AppData" / "Local")) / "Android" / "Sdk"
    elif system == "Darwin":
        cand = home / "Library" / "Android" / "sdk"
    else:
        cand = home / "Android" / "Sdk"
    return cand if cand.is_dir() else None


def escape_properties_path(p: Path) -> str:
    return str(p.resolve()).replace("\\", "\\\\").replace(":", "\\:")


def inspect_aar(aar: Path, limit=40):
    with zipfile.ZipFile(aar) as z:
        names = z.namelist()
        abis = sorted({n.split("/")[1] for n in names if n.startswith("jni/") and n.endswith(".so")})
        classes = []
        if "classes.jar" in names:
            with zipfile.ZipFile(io.BytesIO(z.read("classes.jar"))) as cj:
                classes = sorted(n[:-6].replace("/", ".") for n in cj.namelist()
                                 if n.endswith(".class") and "$" not in n
                                 and not n.endswith(("BuildConfig.class", "R.class")))
    return classes[:limit], abis


def _download(url) -> bytes:
    with urllib.request.urlopen(url, timeout=30) as r:
        return r.read()


def published_sha256(gradle_ver, kind):
    """Gradle's published checksum for gradle-<ver>-<kind>, e.g. kind 'wrapper.jar'."""
    text = _download(GRADLE_SHA256.format(ver=gradle_ver, kind=kind)).decode("ascii").strip()
    if not re.fullmatch(r"[0-9a-f]{64}", text):
        raise ValueError(f"unexpected checksum file for gradle-{gradle_ver}-{kind}")
    return text


def fetch_wrapper(out: Path, gradle_ver: str) -> bool:
    """Download gradlew, gradlew.bat and the wrapper jar, writing them only if the
    jar matches Gradle's published checksum."""
    base = WRAPPER_BASE.format(ver=gradle_ver)
    try:
        expected = published_sha256(gradle_ver, "wrapper.jar")
        files = {rel: _download(base + rel) for rel in WRAPPER_FILES}
    except Exception as e:
        print(f"  ! Couldn't download the Gradle wrapper ({e}).")
        return False
    actual = hashlib.sha256(files["gradle/wrapper/gradle-wrapper.jar"]).hexdigest()
    if actual != expected:
        print(f"  ! The downloaded gradle-wrapper.jar doesn't match Gradle's published "
              f"checksum for {gradle_ver} (expected {expected}, got {actual}), so it "
              "wasn't saved.")
        return False
    for rel, data in files.items():
        dest = out / rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(data)
    gw = out / "gradlew"
    gw.chmod(gw.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
    return True


# ====================================================================== templates

def settings_gradle(name):
    return f'''
pluginManagement {{
    repositories {{
        google()
        mavenCentral()
        gradlePluginPortal()
    }}
}}

dependencyResolutionManagement {{
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {{
        google()
        mavenCentral()
    }}
}}

rootProject.name = "{name}"
include(":app")
'''


def root_build_gradle(agp):
    return f'''
plugins {{
    id("com.android.application") version "{agp}" apply false
}}
'''


def app_build_gradle(pkg, aar_name, compile_sdk, min_sdk):
    return f'''
plugins {{
    id("com.android.application")
}}

android {{
    namespace = "{pkg}"
    compileSdk = {compile_sdk}

    defaultConfig {{
        applicationId = "{pkg}"
        minSdk = {min_sdk}
        targetSdk = {compile_sdk}
        versionCode = 1
        versionName = "0.1"
    }}

    buildTypes {{
        release {{
            isMinifyEnabled = false
        }}
    }}

    compileOptions {{
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }}
}}

dependencies {{
    // Local DefraDB Android library. A file dependency does NOT pull in
    // transitive deps - add any the .aar needs here explicitly.
    implementation(files("libs/{aar_name}"))
}}
'''


GRADLE_PROPERTIES = '''
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
android.nonTransitiveRClass=true
'''


def gradle_wrapper_properties(ver, dist_sha256=None):
    # With distributionSha256Sum the wrapper refuses a distribution that doesn't match.
    sha_line = f"distributionSha256Sum={dist_sha256}\n" if dist_sha256 else ""
    return f'''
distributionBase=GRADLE_USER_HOME
distributionPath=wrapper/dists
{sha_line}distributionUrl=https\\://services.gradle.org/distributions/gradle-{ver}-bin.zip
networkTimeout=10000
validateDistributionUrl=true
zipStoreBase=GRADLE_USER_HOME
zipStorePath=wrapper/dists
'''


def manifest(name):
    return f'''
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
    <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />

    <application
        android:label="{name}"
        android:theme="@android:style/Theme.Material.Light">
        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
'''


def _class_list(classes):
    return "\n".join(f" *   {c}" for c in classes) or " *   (none found)"


def main_activity(pkg, classes, template="node"):
    if template == "blank":
        return blank_activity(pkg, classes)
    return node_activity(pkg, classes)


def blank_activity(pkg, classes):
    return f'''
package {pkg};

import android.app.Activity;
import android.os.Bundle;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * An empty activity. The DefraDB .aar is linked from app/libs, so its classes
 * can be imported; the "node" template of the wizard shows how to start a node.
 *
 * Classes found in the linked DefraDB .aar:
{_class_list(classes)}
 */
public class MainActivity extends Activity {{

    @Override
    protected void onCreate(Bundle savedInstanceState) {{
        super.onCreate(savedInstanceState);

        TextView text = new TextView(this);
        text.setPadding(48, 48, 48, 48);
        text.setText("Hello, world!");

        // On Android 15 and later, apps targeting API 35+ are drawn edge to edge,
        // behind the status and navigation bars. fitsSystemWindows insets the
        // content so it isn't hidden under them.
        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.addView(text);
        setContentView(root);
    }}
}}
'''


def node_activity(pkg, classes):
    return f'''
package {pkg};

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;

import source.defra.DefraCollectionOptions;
import source.defra.DefraException;
import source.defra.DefraNode;
import source.defra.DefraNodeInitOptions;

/**
 * Starts a DefraDB node in app-private storage, adds a User collection and a
 * document to it, and shows the result of querying it.
 *
 * Classes found in the linked DefraDB .aar:
{_class_list(classes)}
 */
public class MainActivity extends Activity {{

    private static final String TAG = "DefraApp";
    private static final String SCHEMA = "type User {{ name: String age: Int }}";

    private final StringBuilder output = new StringBuilder();
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {{
        super.onCreate(savedInstanceState);

        status = new TextView(this);
        status.setPadding(48, 48, 48, 48);
        status.setTextIsSelectable(true);

        // On Android 15 and later, apps targeting API 35+ are drawn edge to edge,
        // behind the status and navigation bars. fitsSystemWindows insets the
        // content so it isn't hidden under them.
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(status);
        setContentView(scroll);

        // App-private storage, which needs no permission.
        File defraRoot = new File(getFilesDir(), "defradb");

        // DefraDB calls block, so they run off the main thread.
        new Thread(() -> runDemo(defraRoot), "defradb-demo").start();
    }}

    private void runDemo(File defraRoot) {{
        show("DefraDB root: " + defraRoot.getAbsolutePath());
        if (!defraRoot.exists() && !defraRoot.mkdirs()) {{
            show("Failed to create " + defraRoot);
            return;
        }}

        DefraNodeInitOptions options = new DefraNodeInitOptions();
        options.dbPath = defraRoot.getAbsolutePath();  // kept between runs

        DefraNode node = null;
        try {{
            node = new DefraNode(options);
            show("Node started: DefraDB " + node.getVersion(false, false).trim());

            // The database is kept between runs, so the collection and the
            // document are added only the first time.
            DefraCollectionOptions users = new DefraCollectionOptions();
            users.name = "User";
            if (!hasCollection(node, users.name)) {{
                node.addCollection(SCHEMA);
                show("Added collection: " + SCHEMA);
            }}
            String alice = node.executeQuery(
                    "{{ User(filter: {{name: {{_eq: \\"Alice\\"}}}}) {{ _docID }} }}", "", "");
            if (!alice.contains("_docID")) {{
                node.addDocument("{{\\"name\\": \\"Alice\\", \\"age\\": 30}}", false, "", users);
                show("Added document: name Alice, age 30");
            }}

            String result = node.executeQuery("{{ User {{ name age }} }}", "", "");
            show("\\nQuery {{ User {{ name age }} }}:\\n" + result);
        }} catch (DefraException | RuntimeException | LinkageError e) {{
            // LinkageError covers DefraDB's native library failing to load.
            Log.e(TAG, "DefraDB demo failed", e);
            show("\\nError: " + e);
        }} finally {{
            if (node != null) {{
                try {{
                    node.close();
                }} catch (DefraException e) {{
                    Log.w(TAG, "Closing the node failed", e);
                }}
            }}
        }}
    }}

    private static boolean hasCollection(DefraNode node, String name) {{
        try {{
            node.getCollectionByName(name);
            return true;
        }} catch (DefraException e) {{
            return false;
        }}
    }}

    /** Adds a line to the on-screen output and to Logcat. */
    private void show(String line) {{
        Log.i(TAG, line);
        synchronized (output) {{
            output.append(line).append('\\n');
            String text = output.toString();
            runOnUiThread(() -> status.setText(text));
        }}
    }}
}}
'''


GITIGNORE = '''
*.iml
.gradle/
/local.properties
/.idea/
.DS_Store
/build/
/app/build/
/captures/
.externalNativeBuild/
.cxx/
'''


# ====================================================================== generate

def aar_min_sdk(aar: Path):
    """The minSdkVersion the .aar's manifest declares, or None."""
    with zipfile.ZipFile(aar) as z:
        text = z.read("AndroidManifest.xml").decode("utf-8", errors="replace")
    m = re.search(r'android:minSdkVersion\s*=\s*"(\d+)"', text)
    return int(m.group(1)) if m else None


def resolve_min_sdk(cfg, aar: Path):
    """MIN_SDK if set (it must not be below the .aar's), else the .aar's, else 21."""
    required = aar_min_sdk(aar)
    chosen = cfg["MIN_SDK"]
    if chosen is None:
        chosen = required or 21
    elif required and chosen < required:
        raise ConfigError(f"MIN_SDK is {chosen}, but {aar.name} requires at least {required}, so "
                          f"the app wouldn't build. Set MIN_SDK to {required} or higher, or "
                          "leave it blank to use the .aar's minimum.")
    if chosen > cfg["COMPILE_SDK"]:
        raise ConfigError(f"{aar.name} requires minSdk {chosen}, which is higher than "
                          f"COMPILE_SDK ({cfg['COMPILE_SDK']}). Raise COMPILE_SDK.")
    return chosen


def generate(cfg):
    out: Path = cfg["PROJECT_DIRECTORY"]
    aar: Path = cfg["DEFRA_AAR_PATH"]
    pkg, name = cfg["PACKAGE_NAME"], cfg["APP_NAME"]
    classes, abis = inspect_aar(aar)
    cfg["MIN_SDK"] = resolve_min_sdk(cfg, aar)  # before any file is written

    write(out / "settings.gradle.kts", settings_gradle(name))
    write(out / "build.gradle.kts", root_build_gradle(cfg["AGP_VERSION"]))
    write(out / "gradle.properties", GRADLE_PROPERTIES)
    try:
        dist_sha256 = published_sha256(cfg["GRADLE_VERSION"], "bin.zip")
    except Exception as e:
        dist_sha256 = None
        print(f"  ! Couldn't get Gradle's checksum for the {cfg['GRADLE_VERSION']} "
              f"distribution ({e}), so gradle-wrapper.properties won't verify it.")
    write(out / "gradle/wrapper/gradle-wrapper.properties",
          gradle_wrapper_properties(cfg["GRADLE_VERSION"], dist_sha256))
    write(out / ".gitignore", GITIGNORE)

    app = out / "app"
    write(app / "build.gradle.kts",
          app_build_gradle(pkg, aar.name, cfg["COMPILE_SDK"], cfg["MIN_SDK"]))
    write(app / "src/main/AndroidManifest.xml", manifest(name))
    write(app / "src/main/java" / Path(*pkg.split(".")) / "MainActivity.java",
          main_activity(pkg, classes, cfg["TEMPLATE"]))
    (app / "libs").mkdir(parents=True, exist_ok=True)
    shutil.copy2(aar, app / "libs" / aar.name)

    sdk = cfg["ANDROID_SDK_PATH"] or detect_sdk_dir()
    if sdk:
        write(out / "local.properties", f"sdk.dir={escape_properties_path(sdk)}\n")

    wrapper_ok = fetch_wrapper(out, cfg["GRADLE_VERSION"])

    print(f"\nCreated '{name}' at {out}")
    print(f"  Linked:      app/libs/{aar.name}")
    print(f"  Template:    {cfg['TEMPLATE']} - {TEMPLATES[cfg['TEMPLATE']]}")
    print(f"  Native ABIs: {', '.join(abis) if abis else 'NONE FOUND'}")
    print(f"  Android SDK: {sdk if sdk else 'not found - Android Studio will ask on first open'}")
    if not wrapper_ok:
        print("  Gradle wrapper not included - Android Studio will offer to create it,"
              " or run `gradle wrapper` in the project folder.")
    if not abis:
        print("\n  ! Warning: the .aar has no jni/<abi>/*.so files, so the app will fail to"
              " load DefraDB's native library at runtime.")
    else:
        for abi, where in NEEDED_ABIS.items():
            if abi not in abis:
                print(f"\n  ! Warning: the .aar has no {abi} library, so the app will crash on"
                      f" {where} when it loads DefraDB.")
    if sdk and not (Path(sdk) / "platforms" / f"android-{cfg['COMPILE_SDK']}").is_dir():
        print(f"\n  ! Warning: the Android SDK at {sdk} has no API {cfg['COMPILE_SDK']} platform,"
              f" which COMPILE_SDK needs. Install it with the SDK Manager, or"
              f" sdkmanager \"platforms;android-{cfg['COMPILE_SDK']}\".")
    print("\nNext: open the folder in Android Studio (File > Open).")


# ====================================================================== main

def find_config():
    """Look for config.ini in the current folder, then next to this script."""
    for folder in (Path.cwd(), Path(__file__).resolve().parent):
        p = folder / CONFIG_NAME
        if p.is_file():
            return p
    return None


def main():
    if len(sys.argv) > 1:
        print("Note: this program takes no arguments; ignoring "
              f"{' '.join(sys.argv[1:])}\n")
    try:
        cfg_path = find_config()
        if cfg_path:
            print(f"Found {cfg_path} - using the values in it.")
            raw = read_config(cfg_path)
            unknown = sorted(set(raw) - set(REQUIRED) - set(OPTIONAL_DEFAULTS))
            if unknown:
                print(f"  ! Ignoring unrecognized keys: {', '.join(unknown)}")
            # Interactively, the project location is always asked for, with the
            # config value as the default.
            can_ask = interactive()
            skip = ("PROJECT_DIRECTORY",) if can_ask else ()
            cfg, errors = validate_all(raw, cfg_path.parent, skip)
            if errors:
                print(f"\nError: {cfg_path.name} has {len(errors)} problem(s):", file=sys.stderr)
                for e in errors:
                    print(f"  - {e}", file=sys.stderr)
                print(f"\nFix these in {cfg_path} and run again.", file=sys.stderr)
                return 1
            for k in REQUIRED:
                if k not in skip:
                    print(f"  {k:<18} = {cfg[k]}")
            if can_ask:
                configured = raw.get("PROJECT_DIRECTORY", "")
                default = (_resolve(configured, cfg_path.parent) if configured
                           else Path.cwd() / cfg["APP_NAME"].replace(" ", ""))
                print()
                _, cfg["PROJECT_DIRECTORY"] = ask_value(
                    "PROJECT_DIRECTORY", "Where should the project be created?", str(default))
                cfg["TEMPLATE"] = ask_template(cfg["TEMPLATE"])
            else:
                print(f"  {'TEMPLATE':<18} = {cfg['TEMPLATE']}")
            cfg["DEFRA_AAR_PATH"] = choose_aar(cfg)
        else:
            raw = prompt_values()
            cfg, errors = validate_all(raw, Path.cwd())
            if errors:  # shouldn't happen - prompts validate as they go
                raise ConfigError("; ".join(errors))
            cfg["DEFRA_AAR_PATH"] = choose_aar(cfg)
            if cfg["DEFRA_AAR_PATH"] != BUILT_AAR:  # a built AAR is found again next time
                raw["DEFRA_AAR_PATH"] = str(cfg["DEFRA_AAR_PATH"])
            if cfg.get("DEFRA_RS_DIR"):
                raw["DEFRA_RS_DIR"] = str(cfg["DEFRA_RS_DIR"])
            save_path = Path.cwd() / CONFIG_NAME
            ans = input(f"\nSave these values to {save_path} for next time? [Y/n]: ")
            if ans.strip().lower() in ("", "y", "yes"):
                write_config(save_path, raw)
                print(f"  Saved {save_path}")
        generate(cfg)
        return 0
    except ConfigError as e:
        print(f"\nError: {e}", file=sys.stderr)
        return 1
    except (KeyboardInterrupt, EOFError):
        print("\nCancelled.", file=sys.stderr)
        return 130
    except OSError as e:
        print(f"\nError: file system problem: {e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())