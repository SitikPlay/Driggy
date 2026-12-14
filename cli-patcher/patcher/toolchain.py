"""Загрузка и запуск инструментов сборки (smali/baksmali, d8/r8, android.jar, uber-apk-signer).

При первом запуске инструменты скачиваются в папку `tools/` с фиксированных
официальных URL (Maven Central, Google Maven, GitHub Releases).
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from typing import List, Optional

SMALI_JAR_URL = "https://repo1.maven.org/maven2/org/apktool/apktool-cli/3.0.3/apktool-cli-3.0.3.jar"
R8_JAR_URL = "https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.7.18/r8-8.7.18.jar"
PLATFORM_ZIP_URL = "https://dl.google.com/android/repository/platform-35_r02.zip"
PLATFORM_MEMBER = "android-35/android.jar"
SIGNER_JAR_URL = (
    "https://github.com/patrickfav/uber-apk-signer/releases/download/v1.3.0/"
    "uber-apk-signer-1.3.0.jar"
)


class Toolchain:
    def __init__(self, tools_dir: str) -> None:
        self.tools_dir = tools_dir
        os.makedirs(tools_dir, exist_ok=True)

    def _download_once(self, url: str, filename: str) -> str:
        target = os.path.join(self.tools_dir, filename)
        if os.path.isfile(target):
            return target
        print(f"  -> Загрузка {filename} ...")
        part = target + ".part"
        with urllib.request.urlopen(url) as resp, open(part, "wb") as out:
            shutil.copyfileobj(resp, out)
        os.replace(part, target)
        return target

    @property
    def smali_jar(self) -> str:
        return self._download_once(SMALI_JAR_URL, "smali.jar")

    @property
    def r8_jar(self) -> str:
        return self._download_once(R8_JAR_URL, "r8.jar")

    @property
    def signer_jar(self) -> str:
        return self._download_once(SIGNER_JAR_URL, "uber-apk-signer.jar")

    @property
    def android_jar(self) -> str:
        path = os.path.join(self.tools_dir, "android.jar")
        if os.path.isfile(path):
            return path
        archive = self._download_once(PLATFORM_ZIP_URL, "platform-35.zip")
        print("  -> Распаковка android.jar ...")
        with zipfile.ZipFile(archive) as zf, open(path, "wb") as out:
            shutil.copyfileobj(zf.open(PLATFORM_MEMBER), out)
        os.remove(archive)
        return path

    def baksmali(self, dex_path: str, out_dir: str, api: int, jobs: int = 2, heap: str = "4g") -> None:
        _run([
            _java(),
            f"-Xmx{heap}",
            "-cp",
            self.smali_jar,
            "com.android.tools.smali.baksmali.Main",
            "d",
            "-a",
            str(api),
            "-j",
            str(jobs),
            "-o",
            out_dir,
            dex_path,
        ])

    def smali(self, smali_dir: str, dex_path: str, api: int, jobs: int = 2, heap: str = "4g") -> None:
        _run([
            _java(),
            f"-Xmx{heap}",
            "-cp",
            self.smali_jar,
            "com.android.tools.smali.smali.Main",
            "a",
            "-a",
            str(api),
            "-j",
            str(jobs),
            "-o",
            dex_path,
            smali_dir,
        ])

    def compile_extension_dex(
        self,
        sources_dir: str,
        work_dir: str,
        min_api: int,
        stubs_dir: Optional[str] = None,
    ) -> str:
        """Компилирует Java-расширение в один classes.dex."""
        classes_dir = os.path.join(work_dir, "ext-classes")
        stubs_classes = os.path.join(work_dir, "ext-stubs")
        dex_dir = os.path.join(work_dir, "ext-dex")
        for folder in (classes_dir, stubs_classes, dex_dir):
            shutil.rmtree(folder, ignore_errors=True)
            os.makedirs(folder, exist_ok=True)

        classpath = self.android_jar
        stub_files = _collect_files(stubs_dir, ".java") if stubs_dir else []
        if stub_files:
            _run([
                _javac(),
                "-nowarn",
                "-Xlint:-options",
                "-encoding",
                "UTF-8",
                "-cp",
                self.android_jar,
                "--release",
                "17",
                "-d",
                stubs_classes,
            ] + stub_files)
            classpath = classpath + os.pathsep + stubs_classes

        java_files = _collect_files(sources_dir, ".java")
        if not java_files:
            raise RuntimeError(f"Не найдены .java файлы в {sources_dir}")

        _run([
            _javac(),
            "-nowarn",
            "-Xlint:-options",
            "-encoding",
            "UTF-8",
            "-cp",
            classpath,
            "--release",
            "17",
            "-d",
            classes_dir,
        ] + java_files)

        class_files = _collect_files(classes_dir, ".class")
        jar_path = os.path.join(work_dir, "extension-classes.jar")
        with zipfile.ZipFile(jar_path, "w", zipfile.ZIP_DEFLATED) as jar:
            for cls in class_files:
                jar.write(cls, os.path.relpath(cls, classes_dir).replace(os.sep, "/"))

        cmd = [
            _java(),
            "-cp",
            self.r8_jar,
            "com.android.tools.r8.D8",
            "--release",
            "--min-api",
            str(min_api),
            "--lib",
            self.android_jar,
        ]
        if stub_files:
            cmd += ["--classpath", stubs_classes]
        cmd += ["--output", dex_dir, jar_path]
        _run(cmd)
        return os.path.join(dex_dir, "classes.dex")

    def sign_apk(
        self,
        unsigned_apk: str,
        out_dir: str,
        keystore: Optional[str] = None,
        alias: str = "androiddebugkey",
        store_pass: str = "android",
        key_pass: str = "android",
    ) -> str:
        """Выравнивает (zipalign) и подписывает APK через uber-apk-signer."""
        os.makedirs(out_dir, exist_ok=True)
        cmd = [
            _java(),
            "-jar",
            self.signer_jar,
            "-a",
            unsigned_apk,
            "-o",
            out_dir,
            "--allowResign",
            "--overwrite",
        ]
        if keystore:
            cmd += [
                "--ks",
                keystore,
                "--ksAlias",
                alias,
                "--ksPass",
                store_pass,
                "--ksKeyPass",
                key_pass,
            ]
        _run(cmd)
        base = os.path.splitext(os.path.basename(unsigned_apk))[0]
        aligned_signed = os.path.join(out_dir, f"{base}-aligned-signed.apk")
        debug_signed = os.path.join(out_dir, f"{base}-aligned-debugSigned.apk")
        for candidate in (aligned_signed, debug_signed):
            if os.path.isfile(candidate):
                return candidate
        raise RuntimeError(f"uber-apk-signer не создал подписанный APK в {out_dir}")


def _collect_files(root: str, suffix: str) -> List[str]:
    result: List[str] = []
    if not root or not os.path.isdir(root):
        return result
    for dirpath, _dirs, files in os.walk(root):
        for name in files:
            if name.endswith(suffix):
                result.append(os.path.join(dirpath, name))
    return sorted(result)


def _javac() -> str:
    found = shutil.which("javac")
    if not found:
        raise RuntimeError(
            "Не найден javac (нужен установленный JDK 17 или новее, а не только JRE)."
        )
    return found


def _java() -> str:
    javac = shutil.which("javac")
    if javac:
        exe = "java.exe" if os.name == "nt" else "java"
        beside = os.path.join(os.path.dirname(os.path.abspath(javac)), exe)
        if os.path.isfile(beside):
            return beside
    found = shutil.which("java")
    if not found:
        raise RuntimeError("Не найдена команда java. Установи JDK 17+ и добавь в PATH.")
    return found


def _run(command: List[str]) -> None:
    env = dict(os.environ)
    env.pop("JAVA_TOOL_OPTIONS", None)
    proc = subprocess.run(command, capture_output=True, text=True, env=env)
    if proc.returncode != 0:
        sys.stderr.write((proc.stdout or "") + (proc.stderr or ""))
        raise RuntimeError(f"Ошибка выполнения команды: {' '.join(command[:4])}")
