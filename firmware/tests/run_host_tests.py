#!/usr/bin/env python3
"""Build and run the firmware's portable logic with the native C compiler."""
import os
from pathlib import Path
import shlex
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
IDF = Path(os.environ.get("IDF_PATH", Path.home() / "esp" / "esp-idf"))
CJSON = IDF / "components" / "json" / "cJSON"
MODULES = ("note_logic", "config_store", "notes_store")


def main():
    if not (CJSON / "cJSON.c").is_file():
        raise SystemExit("Set IDF_PATH to ESP-IDF 5.4 with its cJSON submodule initialized.")
    build = ROOT / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="host-tests-", dir=build) as temp:
        work = Path(temp)
        template = (ROOT / "config" / "config.example.json").read_bytes()
        (work / "config_template.h").write_text(
            "static const char config_template[] = {"
            + ",".join(str(byte) for byte in template) + ",0};\n"
        )
        compiler = shlex.split(os.environ.get("CC", "cc"))
        compiler += ["-std=c11", "-D_POSIX_C_SOURCE=200809L", "-Wall", "-Wextra", "-Werror"]
        compiler += [f"-I{work}", f"-I{CJSON}"]
        sanitizers = os.environ.get("SANITIZERS")
        if sanitizers:
            compiler += [f"-fsanitize={sanitizers}", "-fno-sanitize-recover=all"]
        for name in MODULES:
            module = ROOT / "components" / name
            compiler += [f"-I{module}", str(module / f"{name}.c")]
        compiler += [str(CJSON / "cJSON.c"), str(ROOT / "tests" / "test_firmware.c"),
                     "-lm", "-o", str(work / "test_firmware")]
        subprocess.run(compiler, cwd=work, check=True)
        subprocess.run([str(work / "test_firmware")], cwd=work, check=True)


if __name__ == "__main__":
    main()
