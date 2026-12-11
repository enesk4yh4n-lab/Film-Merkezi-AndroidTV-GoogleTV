"""Turn the independent adapter AAR and its resolved dependencies into installable DEX."""

import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, required=True)
    parser.add_argument("--sdk-api", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--d8-jar", type=Path)
    arguments = parser.parse_args()

    sdk = Path(os.environ["ANDROID_HOME"])
    java = Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")
    d8 = arguments.d8_jar or sdk / "build-tools/36.1.0/lib/d8.jar"
    platform = sdk / "platforms/android-37.0/android.jar"
    libraries = (arguments.build / "standalone-runtime.txt").read_text().splitlines()
    desugar_runtime, desugar_config = map(Path, (arguments.build / "standalone-desugar.txt").read_text().splitlines())
    inputs = [arguments.build / "outputs/aar/standalone-debug.aar", *map(Path, libraries)]
    arguments.output.parent.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory() as path:
        work = Path(path)
        config = work / "desugar.json"
        with zipfile.ZipFile(desugar_config) as archive:
            config.write_bytes(archive.read("META-INF/desugar/d8/desugar.json"))
        keep = work / "desugar-keep.pro"
        runtime = work / "library"
        runtime.mkdir()
        program = []
        resources = {}
        for index, source in enumerate(inputs):
            with zipfile.ZipFile(source) as archive:
                if source.suffix == ".aar":
                    nested = work / f"input-{index}.jar"
                    nested.write_bytes(archive.read("classes.jar"))
                    program.append(nested)
                else:
                    program.append(source)
                    for name in archive.namelist():
                        if name.endswith(".properties") or name.startswith("META-INF/services/"):
                            resources.setdefault(name, archive.read(name))
        with arguments.output.with_suffix(".d8.log").open("wb") as log:
            subprocess.run(
                [java, "-cp", d8, "com.android.tools.r8.D8", "--release", "--min-api", "23",
                 "--lib", platform, "--classpath", arguments.sdk_api, "--desugared-lib", config,
                 "--desugared-lib-pg-conf-output", keep, "--output", work, *program],
                check=True, stdout=log, stderr=subprocess.STDOUT,
            )
            if keep.exists() and keep.stat().st_size:
                subprocess.run(
                    [java, "-cp", d8, "com.android.tools.r8.L8", "--release", "--min-api", "23",
                     "--lib", platform, "--desugared-lib", config, "--pg-conf", keep,
                     "--output", runtime, desugar_runtime, desugar_config],
                    check=True, stdout=log, stderr=subprocess.STDOUT,
                )
        dex = sorted(work.glob("classes*.dex"))
        if not dex:
            raise RuntimeError("Independent build did not produce any DEX files")
        dex.extend(sorted(runtime.glob("classes*.dex")))
        with zipfile.ZipFile(arguments.output, "w", zipfile.ZIP_DEFLATED) as archive:
            for index, artifact in enumerate(dex, start=1):
                name = "classes.dex" if index == 1 else f"classes{index}.dex"
                archive.write(artifact, name)
            for name, data in sorted(resources.items()):
                archive.writestr(name, data)
    print(f"{arguments.output.name}: {arguments.output.stat().st_size} bytes")


if __name__ == "__main__":
    main()
