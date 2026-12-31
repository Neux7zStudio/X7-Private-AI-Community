# SPDX-License-Identifier: AGPL-3.0-only
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request

root = Path(__file__).resolve().parent
os.chdir(root)
work = root / "work"
work.mkdir(exist_ok=True)
hashes = json.loads(Path("dependencies/sha256.json").read_text())


def verify(path, expected):
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
            raise SystemExit(f"SHA-256 mismatch: {path.name}")


def source(name, path, destination=None):
    target = destination or work / name
    marker = target / ".x7-source"
    if marker.is_file() and marker.read_text() == hashes[name]:
        return
    if target.exists() and any(target.iterdir()):
        raise SystemExit(f"Review existing source folder: {target}")
    url = "https://codeload.github.com/" + path
    archive = root / "dependencies" / (name + ".tar.gz")
    if not archive.is_file():
        with tempfile.TemporaryDirectory(dir=archive.parent) as tmp:
            part = Path(tmp) / "download"
            print(f"Downloading {name}", flush=True)
            with urllib.request.urlopen(url, timeout=90) as response, part.open("wb") as stream:
                shutil.copyfileobj(response, stream)
            verify(part, hashes[name])
            part.replace(archive)
    verify(archive, hashes[name])
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=work) as tmp:
        with tarfile.open(archive, "r:gz") as src:
            src.extractall(tmp, filter="data")
        folder, = Path(tmp).iterdir()
        if not (folder / "CMakeLists.txt").is_file():
            raise SystemExit(f"Missing sources: {name}")
        if target.exists():
            target.rmdir()
        folder.rename(target)
    marker.write_text(hashes[name])


def android():
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        raise SystemExit("Set ANDROID_HOME to the Android SDK directory.")
    ndk = Path(sdk) / "ndk/27.1.12297006"
    host = {"Windows": "windows", "Linux": "linux", "Darwin": "darwin"}[platform.system()]
    strip = ndk / "toolchains/llvm/prebuilt" / (host + "-x86_64") / "bin/llvm-strip"
    if os.name == "nt" and not shutil.which("cl"):
        raise SystemExit("Run in the x64 Native Tools Command Prompt for Visual Studio.")
    if not (ndk / "build/cmake/android.toolchain.cmake").is_file():
        raise SystemExit(f"Install Android NDK at {ndk}")
    source("vk-headers", "KhronosGroup/Vulkan-Headers/tar.gz/b32b336a4e540ca06c830c48deee337b6f5bca20")
    shaderc = work / "shaderc"
    upstream = work / "llama/ggml/src/ggml-vulkan/cmake/shaderc/sources.json"
    manifest = json.loads(upstream.read_text())
    for lib in ("shaderc", "glslang", "spirv-tools", "spirv-headers"):
        path = manifest[lib]["url"].removeprefix("https://codeload.github.com/")
        source(lib, path, shaderc if lib == "shaderc" else shaderc / "third_party" / lib)
    for abi in ("arm64-v8a", "x86_64"):
        for project, target in ((".", "x7ai"), ("voice", "x7voice")):
            out = work / (target + "-" + abi)
            options = ["cmake", "-S", project, "-B", out, "-G", "Ninja",
                       "-DCMAKE_BUILD_TYPE=Release", "-DANDROID_PLATFORM=android-29",
                       "-DANDROID_ABI=" + abi, "-DANDROID_STL=c++_static",
                       "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                       "-DCMAKE_TOOLCHAIN_FILE=" + (ndk / "build/cmake/android.toolchain.cmake").as_posix()]
            if target == "x7ai" and abi == "arm64-v8a":
                options.append("-DGGML_VULKAN_SHADERC_SOURCE_DIR=" + shaderc.as_posix())
            subprocess.run(options, check=True)
            subprocess.run(["cmake", "--build", out, "--target", target], check=True)
        libs = Path("app/src/main/jniLibs") / abi
        names = ["x7ai", "x7voice"] + (["x7cpu", "x7arch"] if abi == "arm64-v8a" else [])
        subprocess.run([strip, *[libs / ("lib" + name + ".so") for name in names]], check=True)
    gradle = [str(root / "gradlew.bat")] if os.name == "nt" else ["sh", "gradlew"]
    subprocess.run(gradle + [":app:test", ":app:assembleRelease"], check=True)


def ios():
    if platform.system() != "Darwin":
        raise SystemExit("The iOS build needs macOS and Xcode.")
    apple = work / "build-apple"
    apple.mkdir(exist_ok=True)
    flags = apple / "BuildPaths.xcconfig"
    flags.write_text("".join(
        f'{key} = $(inherited) "-ffile-prefix-map={root}=."\n'
        for key in ("OTHER_CFLAGS", "OTHER_CPLUSPLUSFLAGS")
    ))
    os.environ["XCODE_XCCONFIG_FILE"] = str(flags)
    if not (apple / "llama.xcframework").exists():
        subprocess.run(["bash", "build-xcframework.sh", "ios-device", "ios-sim"],
                       cwd=work / "llama", check=True)
        (work / "llama/build-apple/llama.xcframework").rename(apple / "llama.xcframework")
    kit = apple / "VoiceKit"
    if not (kit / "X7Voice.xcframework").exists():
        kit.mkdir(exist_ok=True)
        command = ["xcodebuild", "-create-xcframework"]
        for sdk in ("iphoneos", "iphonesimulator"):
            out = work / ("voice-" + sdk)
            subprocess.run(["cmake", "-S", "voice", "-B", out, "-G", "Xcode",
                            "-DCMAKE_SYSTEM_NAME=iOS", "-DCMAKE_OSX_ARCHITECTURES=arm64",
                            "-DCMAKE_OSX_DEPLOYMENT_TARGET=17.4", "-DCMAKE_OSX_SYSROOT=" + sdk,
                            "-DCMAKE_XCODE_ATTRIBUTE_CODE_SIGNING_ALLOWED=NO"], check=True)
            subprocess.run(["cmake", "--build", out, "--config", "Release", "--target", "x7voice",
                            "--", "-sdk", sdk, "CODE_SIGNING_ALLOWED=NO", "ARCHS=arm64"], check=True)
            command.extend(["-framework", out / ("Release-" + sdk) / "X7Voice.framework"])
        subprocess.run(command + ["-output", kit / "X7Voice.xcframework"], check=True)
    subprocess.run(["xcodegen", "generate"], cwd="ios", check=True)


parser = argparse.ArgumentParser(description="Build X7 Private AI Community from source")
parser.add_argument("target", choices=["android", "ios"])
args = parser.parse_args()
os.environ.setdefault("CMAKE_BUILD_PARALLEL_LEVEL", "6")
verify(Path("models/ggml-tiny-q5_1.bin"), hashes["tiny"])
source("llama", "ggml-org/llama.cpp/tar.gz/eab7ba7ffcc21ecc0ec05004cf14c7ebdfc3cb2d")
source("whisper", "ggml-org/whisper.cpp/tar.gz/refs/tags/v1.9.6")
if args.target == "android":
    android()
else:
    ios()
