#!/usr/bin/env python3
"""Makes the pictures and the video of the README in a real IDE, with the project in docs/screenshots/demo.

    make.py <IntelliJ IDEA.app> <the plugin's ZIP> [<script> [<folder for the pictures>]]

With youtube.txt as the script, it makes the video for YouTube and its thumbnail instead. To check something in a real IDE, write another
script, and set DEMO to the folder of another project. It prints what the script has found, and the errors in the IDE's log.

Only for macOS, and with Blood installed. Settings and the project are in a new temporary folder, so an installed IDE isn't
affected. The IDE's window has to stay in sight.

A recording is thrown away if the IDE's log has an error, since the IDE shows that in its corner, or if code is red in it. A script that
is about errors in the code says so in a line `# Shows errors`.
"""
import os
import pathlib
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import zipfile


def main():
    here = pathlib.Path(__file__).resolve().parent
    ide, plugin = pathlib.Path(sys.argv[1]).resolve(), sys.argv[2]
    script = pathlib.Path(sys.argv[3] if len(sys.argv) > 3 else here / "script.txt").resolve()
    pictures = pathlib.Path(sys.argv[4] if len(sys.argv) > 4 else here.parent).resolve()
    temp = pathlib.Path(tempfile.mkdtemp(prefix="blood-shot-")).resolve()  # /var is a link on macOS, and a file opened through it could be outside the project
    plugins, project, out = temp / "plugins", temp / "shop", temp / "out"
    out.mkdir()
    # Without a folder for the settings, the IDE offers to import those of the installed one, and restarts with its projects
    (temp / "config/options").mkdir(parents=True)
    (temp / "config/options/other.xml").write_text('<application/>')
    # JetBrains Air has a button and a tool window of its own, which aren't about this plugin
    (temp / "config/disabled_plugins.txt").write_text("com.intellij.air\n")
    shutil.copytree(os.environ.get("DEMO", here.parent / "demo"), project, ignore=shutil.ignore_patterns(".blood"))
    with zipfile.ZipFile(plugin) as archive: archive.extractall(plugins)

    contents, classes, shot = ide / "Contents", temp / "classes", plugins / "shot/lib/shot.jar"
    shot.parent.mkdir(parents=True)
    arguments = temp / "javac.txt"
    arguments.write_text('-cp "' + os.pathsep.join(str(jar) for jar in (contents / "lib").rglob("*.jar")) + '"\n')
    subprocess.run([contents / "jbr/Contents/Home/bin/javac", "-proc:none", "-nowarn", "-Xlint:none", "-d", classes, f"@{arguments}", here / "Shot.java"], check=True)
    with zipfile.ZipFile(shot, "w") as jar:
        for compiled in classes.rglob("*.class"): jar.write(compiled, compiled.relative_to(classes))
        jar.writestr("META-INF/plugin.xml", '<idea-plugin><id>shot</id><name>Shot</name><vendor>-</vendor><version>1</version><depends>com.intellij.modules.platform</depends>'
                     '<extensions defaultExtensionNs="com.intellij"><postStartupActivity implementation="Shot"/></extensions></idea-plugin>')

    (temp / "idea.properties").write_text("".join(f"idea.{name}.path={temp / name}\n" for name in ("config", "system", "plugins", "log")))
    options = "-Dproject.tree.structure.show.url=false -Didea.trust.all.projects=true -Djb.consents.confirmation.enabled=false -Didea.initially.ask.config=never -Dide.show.tips.on.startup.default.value=false"
    environment = os.environ | {"IDEA_PROPERTIES": str(temp / "idea.properties"), "JAVA_TOOL_OPTIONS": options, "SHOT_SCRIPT": str(script), "SHOT_OUT": str(out)}
    with open(temp / "output.txt", "wb") as output:
        running = subprocess.Popen([contents / "MacOS/idea", project], env=environment, stdout=output, stderr=output)
        try:
            for _ in range(240):
                time.sleep(1)
                if (out / "done").exists() or (out / "failed").exists() or running.poll() is not None: break
        finally:
            running.terminate()
            running.wait(30)
            # An IDE that restarts itself is another process
            for line in subprocess.run(["ps", "-axEwwo", "pid=,command="], capture_output=True, text=True).stdout.splitlines():
                if f"IDEA_PROPERTIES={temp}/" in line and "MacOS/idea" in line: os.kill(int(line.split()[0]), signal.SIGTERM)
    if not (out / "done").exists():
        sys.exit(f"It failed: {(out / 'failed').read_text() if (out / 'failed').exists() else 'no answer'}. See {temp}/log/idea.log")
    said = (out / "said.txt").read_text() if (out / "said.txt").exists() else ""
    print(said, end="")
    errors = [line for line in (temp / "log/idea.log").read_text(errors="replace").splitlines() if " ERROR " in line or " SEVERE " in line]
    print(f"Errors in the log: {len(errors)}", *errors[:5], sep="\n")
    print(f"The log is {temp}/log/idea.log")
    red = [line for line in said.splitlines() if line.startswith("red at ") and not line.endswith(" none")]
    if any(out.glob("frame*.png")) and (errors or red and "# Shows errors" not in script.read_text().splitlines()):
        sys.exit("It failed: no demo may show " + ("an error of the IDE" if errors else "red code"))
    pictures.mkdir(parents=True, exist_ok=True)
    for picture in out.glob("*.png"):
        if not picture.name.startswith("frame"): shutil.copy(picture, pictures)
    if (out / "captions.txt").exists(): subprocess.run(["swift", here / "video.swift", out, pictures / "youtube.png", pictures / "youtube.mp4"], check=True)
    elif any(out.glob("frame*.png")):
        # The recording of a feature has the name of its script, and needs no MP4
        name = "video" if script.stem == "script" else script.stem
        subprocess.run(["swift", here / "video.swift", out, pictures / f"{name}.gif", (pictures if name == "video" else out) / f"{name}.mp4"], check=True)
    print(f"The pictures are in {pictures}")


main()
