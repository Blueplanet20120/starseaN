# Copyright 2026, Asterisk4Magisk contributors
# SPDX-License-Identifier: GPL-3.0

"""Build the Android module with the supplied SDK and NDK."""

import argparse
from contextlib import ExitStack
import hashlib
import json
import os
import platform
import re
from pathlib import Path
import subprocess
import tempfile
import shutil
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PAYLOAD = ("libasterisk_enhance.so", "libae_resolver29.so", "runtime-identity.prop")
TARGETS = {
    "x86_64": "x86_64-linux-android",
    "arm64-v8a": "aarch64-linux-android",
    "armeabi-v7a": "armv7a-linux-androideabi",
    "x86": "i686-linux-android",
}


def ndk_toolchain(ndk):
    host = platform.system()
    host_tag = {
        "Windows": "windows-x86_64",
        "Linux": "linux-x86_64",
        "Darwin": "darwin-x86_64",
    }.get(host)
    if host_tag is None:
        raise RuntimeError(f"No Android NDK host toolchain is defined for {host}")
    directory = ndk / "toolchains/llvm/prebuilt" / host_tag / "bin"
    if not directory.is_dir():
        raise FileNotFoundError(f"Android NDK host toolchain is missing: {directory}")
    return directory


def build_tool(directory, name):
    suffix = ".exe" if platform.system() == "Windows" else ""
    executable = directory / (name + suffix)
    if not executable.is_file():
        raise FileNotFoundError(f"Required build tool is missing: {executable}")
    return executable


def build_tools_directory(sdk):
    """Use the newest installed build-tools that actually contains aidl.

    CI images ship 37.0.0. A local SDK may only have 36.x, and aidl from that
    release still compiles these interfaces.
    """
    root = sdk / "build-tools"
    if not root.is_dir():
        raise FileNotFoundError(f"Android build-tools directory is missing: {root}")
    suffix = ".exe" if platform.system() == "Windows" else ""
    candidates = []
    for directory in root.iterdir():
        if not directory.is_dir() or not (directory / ("aidl" + suffix)).is_file():
            continue
        parts = []
        for piece in directory.name.split("."):
            if not piece.isdigit():
                parts = None
                break
            parts.append(int(piece))
        if parts:
            candidates.append((tuple(parts), directory))
    if not candidates:
        raise FileNotFoundError(f"aidl was not found under {root}")
    candidates.sort()
    return candidates[-1][1]


def source_digest():
    digest = hashlib.sha256()
    for directory in ("native", "third_party"):
        for source in sorted((ROOT / directory).rglob("*")):
            if source.is_file():
                digest.update(source.relative_to(ROOT).as_posix().encode() + b"\0")
                digest.update(source.read_bytes().replace(b"\r\n", b"\n"))
    for name in ("tools/build.py", "module/module.prop"):
        digest.update((ROOT / name).read_bytes().replace(b"\r\n", b"\n"))
    return digest


def module_properties():
    properties = dict(
        line.split("=", 1)
        for line in (ROOT / "module/module.prop").read_text().splitlines()
        if "=" in line
    )
    version = properties["version"]
    if (
        not re.fullmatch(r"[A-Za-z0-9._+-]{1,64}", version)
        or not properties["versionCode"].isdigit()
    ):
        raise ValueError("Invalid runtime module version")
    return properties


def generate_aidl(sdk, generated, environment):
    aidl_compiler = build_tool(build_tools_directory(sdk), "aidl")
    aidl = ROOT / "third_party/aosp-dnsresolver-v1"
    (generated / "src").mkdir(parents=True, exist_ok=True)
    (generated / "include").mkdir(parents=True, exist_ok=True)
    definitions = [
        aidl / "android/net/IDnsResolver.aidl",
        aidl / "android/net/ResolverParamsParcel.aidl",
        aidl / "android/net/metrics/INetdEventListener.aidl",
    ]
    frozen_hash = (aidl / ".hash").read_text().strip()
    subprocess.run(
        [
            str(aidl_compiler),
            "--lang=ndk",
            "--structured",
            "--version=1",
            f"--hash={frozen_hash}",
            "--min_sdk_version=29",
            "-I",
            str(aidl),
            "-o",
            str(generated / "src"),
            "-h",
            str(generated / "include"),
            *[str(p) for p in definitions],
        ],
        env=environment,
        check=True,
    )


def elf_build_id(readelf, image):
    notes = subprocess.check_output([str(readelf), "-n", str(image)], text=True)
    match = re.search(r"Build ID: ([0-9a-f]+)", notes)
    if not match:
        raise ValueError(f"Missing ELF Build ID: {image}")
    return match[1]


def build_libraries(args, abi, stage, properties, digest, environment):
    toolchain = ndk_toolchain(args.ndk)
    compiler = build_tool(toolchain, "clang++")
    c_compiler = build_tool(toolchain, "clang")
    strip = build_tool(toolchain, "llvm-strip")
    readelf = build_tool(toolchain, "llvm-readelf")
    generated = stage / "aidl"
    objects = args.work_directory / "objects" / abi
    objects.mkdir(parents=True, exist_ok=True)
    output = stage / "release" / abi
    symbols = stage / "symbols" / abi
    output.mkdir(parents=True)
    symbols.mkdir(parents=True)
    library = symbols / "libasterisk_enhance.so"
    digest.update(f"abi={abi};sdk={args.min_sdk};ndk=".encode())
    digest.update((args.ndk / "source.properties").read_bytes())
    identity = digest.hexdigest()
    # write_bytes keeps LF on Python older than 3.10, which has no Path.write_text(newline=).
    (objects / "ae_build_identity.h").write_bytes(
        (
            "#define AE_MODULE_VERSION_CODE "
            + json.dumps(properties["versionCode"])
            + "\n"
            + "#define AE_MODULE_VERSION "
            + json.dumps(properties["version"])
            + "\n"
            + "#define AE_MODULE_BUILD_ID "
            + json.dumps(identity)
            + "\n"
        ).encode()
    )
    (output / "runtime-identity.prop").write_bytes(("buildId=" + identity + "\n").encode())
    target = TARGETS[abi] + str(args.min_sdk)
    compile_flags = [
        "-O2",
        "-gline-tables-only",
        "-fdebug-compilation-dir=.",
        f"-ffile-prefix-map={ROOT}=.",
        "-fPIC",
        "-fvisibility=hidden",
        "-ffunction-sections",
        "-fdata-sections",
        "-Wall",
        "-Wextra",
        "-Werror",
    ]
    cpp_flags = ["-std=c++17", *compile_flags, "-fno-exceptions", "-fno-rtti"]
    link_flags = [
        "-shared", "-static-libstdc++", "-Wl,--build-id,--gc-sections,--no-undefined-version"
    ]
    core_objects = []
    for source in sorted((ROOT / "native/common").glob("*.c")):
        obj = objects / (source.stem + ".o")
        subprocess.run(
            [
                str(c_compiler),
                f"--target={target}",
                "-std=c17",
                *compile_flags,
                "-c",
                str(source),
                "-o",
                str(obj),
            ],
            env=environment,
            check=True,
        )
        core_objects.append(str(obj))
    for source in ("platform_cache_list", "platform_legacy27"):
        platform_object = objects / (source + ".o")
        subprocess.run(
            [
                str(compiler),
                f"--target={target}",
                *cpp_flags,
                "-D_LIBCPP_ABI_NAMESPACE=__1",
                "-c",
                str(ROOT / "native/netd" / (source + ".cpp")),
                "-o",
                str(platform_object),
            ],
            env=environment,
            check=True,
        )
        core_objects.append(str(platform_object))
    module_sources = [
        str(p)
        for p in sorted((ROOT / "native/netd").glob("*.cpp"))
        if p.name not in ("binder_bridge.cpp", "platform_cache_list.cpp", "platform_legacy27.cpp")
    ]
    module_sources.extend(str(p) for p in sorted((ROOT / "native/broker").glob("*.cpp")))
    command = [
        str(compiler),
        f"--target={target}",
        *cpp_flags,
        *link_flags,
        f"-Wl,--version-script={ROOT / 'native/asterisk_enhance.map'}",
        "-pthread",
        "-I",
        str(objects),
        "-I",
        str(ROOT / "third_party/zygisk-next"),
        *module_sources,
        *core_objects,
        "-llog",
        "-ldl",
        "-o",
        str(library),
    ]
    subprocess.run(command, env=environment, check=True)
    bridge = symbols / "libae_resolver29.so"
    bridge_target = TARGETS[abi] + str(max(29, args.min_sdk))
    subprocess.run(
        [
            str(compiler),
            f"--target={bridge_target}",
            *cpp_flags,
            f"-ffile-prefix-map={generated}=generated",
            *link_flags,
            f"-Wl,--version-script={ROOT / 'native/resolver29.map'}",
            "-I",
            str(generated / "include"),
            "-I",
            str(ROOT / "third_party/binder-ndk-cpp"),
            str(ROOT / "native/netd/binder_bridge.cpp"),
            *[str(p) for p in sorted((generated / "src").rglob("*.cpp"))],
            "-lbinder_ndk",
            "-ldl",
            "-llog",
            "-o",
            str(bridge),
        ],
        env=environment,
        check=True,
    )
    # Archive symbolized libraries with the identity used by runtime INFO.
    shutil.copyfile(output / "runtime-identity.prop", symbols / "runtime-identity.prop")
    for image in (library, bridge):
        subprocess.run(
            [str(strip), "--strip-unneeded", "-o", str(output / image.name), str(image)],
            env=environment,
            check=True,
        )
        if elf_build_id(readelf, image) != elf_build_id(readelf, output / image.name):
            raise ValueError(f"Stripped ELF Build ID mismatch: {image}")


def archive_path(abis):
    name = "asterisk-enhance"
    if len(abis) != len(TARGETS):
        name += "-" + "-".join(abis)
    return ROOT / "dist" / (name + ".zip")


def build_archive(archive, release, abis):
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as package:
        for path in sorted((ROOT / "module").rglob("*")):
            if path.is_file():
                entry = path.relative_to(ROOT / "module").as_posix()
                if path.suffix == ".sh" or entry in ("module.prop", "zn_modules.txt", "sepolicy.rule"):
                    data = path.read_bytes().replace(b"\r\n", b"\n").replace(b"\r", b"\n")
                    package.writestr(entry, data)
                else:
                    package.write(path, entry)
        for abi in abis:
            for entry in PAYLOAD:
                package.write(release / abi / entry, f"lib/{abi}/{entry}")


def stage_payloads(source, destination, abis, scratch):
    # Stage on the destination filesystem so every replacement is a rename.
    destination.mkdir(parents=True, exist_ok=True)
    local = Path(scratch.enter_context(tempfile.TemporaryDirectory(dir=destination)))
    for abi in TARGETS:
        target = destination / abi
        for name in PAYLOAD:
            current = target / name
            replacement = None
            if abi in abis:
                replacement = local / f"{abi}-{name}"
                shutil.copyfile(source / abi / name, replacement)
            elif not current.is_file():
                continue
            backup = None
            if current.is_file():
                backup = local / f"{abi}-{name}.old"
                shutil.copy2(current, backup)
            yield current, replacement, backup


def publish(stage, output, symbols, abis, archive):
    with ExitStack() as scratch:
        if archive:
            archive.parent.mkdir(parents=True, exist_ok=True)
            folder = scratch.enter_context(tempfile.TemporaryDirectory(dir=archive.parent))
            package = Path(folder) / archive.name
            build_archive(package, stage / "release", abis)

        # Finish all copies and backups before changing either exported tree.
        changes = list(stage_payloads(stage / "symbols", symbols, abis, scratch))
        changes.extend(stage_payloads(stage / "release", output, abis, scratch))
        with ExitStack() as rollback:
            for current, replacement, backup in changes:
                if not current.parent.exists():
                    current.parent.mkdir()
                    rollback.callback(current.parent.rmdir)
                if replacement:
                    replacement.replace(current)
                else:
                    current.unlink()
                if backup:
                    rollback.callback(backup.replace, current)
                else:
                    rollback.callback(current.unlink, missing_ok=True)
            # Retire only empty ABI directories. Keep unrelated files intact.
            for root in (symbols, output):
                for abi in TARGETS:
                    directory = root / abi
                    if abi not in abis and directory.is_dir() and not any(directory.iterdir()):
                        directory.rmdir()
                        rollback.callback(directory.mkdir)
            if archive:
                package.replace(archive)
            rollback.pop_all()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--ndk", type=Path, required=True)
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument("--abi", choices=["all", *TARGETS], default="all")
    selection.add_argument("--abis", nargs="+", choices=list(TARGETS))
    parser.add_argument("--min-sdk", type=int, default=26)
    parser.add_argument("--work-directory", type=Path, default=ROOT / "build")
    parser.add_argument("--output-directory", type=Path)
    parser.add_argument("--symbols-directory", type=Path)
    parser.add_argument("--skip-package", action="store_true")
    parser.add_argument("--sdk", type=Path, required=True)
    args = parser.parse_args()
    if args.min_sdk < 26:
        parser.error("The enhancement module requires API26+")
    selected = args.abis or (TARGETS if args.abi == "all" else [args.abi])
    abis = [abi for abi in TARGETS if abi in selected]
    output = args.output_directory or args.work_directory / "release"
    symbols = args.symbols_directory or args.work_directory / "symbols"
    if output.resolve() == symbols.resolve():
        parser.error("Release libraries and debug symbols require separate directories")
    properties = module_properties()
    digest = source_digest()
    environment = os.environ.copy()
    args.work_directory.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.work_directory) as directory:
        stage = Path(directory)
        generate_aidl(args.sdk, stage / "aidl", environment)
        for abi in abis:
            build_libraries(args, abi, stage, properties, digest.copy(), environment)
        archive = None if args.skip_package else archive_path(abis)
        publish(stage, output, symbols, abis, archive)
    print(archive or output)


if __name__ == "__main__":
    main()
