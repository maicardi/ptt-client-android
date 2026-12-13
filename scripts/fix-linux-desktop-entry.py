#!/usr/bin/env python3
"""Correct the jpackage desktop entry before checksumming/signing the DEB."""
import hashlib
import pathlib
import subprocess
import sys
import tempfile

WM_CLASS = "com-github-devapro-pttdroid-desktop-MainKt"

def fix(deb: pathlib.Path):
    deb = deb.resolve()
    with tempfile.TemporaryDirectory(dir=deb.parent, prefix=".desktop-entry-") as work:
        root = pathlib.Path(work) / "root"
        rebuilt = pathlib.Path(work) / "package.deb"
        subprocess.run(["dpkg-deb", "-R", str(deb), str(root)], check=True)
        # The bundled Java runtime also has a directory named legal/java.desktop.
        # Only regular launcher files may be read or changed.
        desktop = [p for p in root.rglob("*.desktop")
                   if p.is_file() and not p.is_symlink() and not p.is_relative_to(root / "DEBIAN")]
        if not desktop:
            raise RuntimeError("No desktop entry in Walkie Talkie DEB")
        changed = {}
        for file in desktop:
            lines = file.read_text(encoding="utf-8").splitlines()
            if "[Desktop Entry]" not in lines or not any(x.startswith("Exec=") for x in lines):
                continue
            lines = [x for x in lines if not x.startswith("StartupWMClass=")]
            at = lines.index("[Desktop Entry]") + 1
            lines.insert(at, "StartupWMClass=" + WM_CLASS)
            icons = [x.partition("=")[2] for x in lines if x.startswith("Icon=")]
            if not icons:
                raise RuntimeError("Desktop entry has no icon")
            if icons[0].startswith("/") and not (root / icons[0].lstrip("/")).is_file():
                raise RuntimeError("Desktop entry icon is not in the package: " + icons[0])
            file.write_text("\n".join(lines)+"\n", encoding="utf-8")
            changed[file.relative_to(root).as_posix()] = hashlib.md5(file.read_bytes()).hexdigest()
        if not changed:
            raise RuntimeError("No application launcher corrected")
        sums = root / "DEBIAN" / "md5sums"
        if sums.exists():
            lines = sums.read_text().splitlines()
            new = []
            for line in lines:
                parts = line.split(maxsplit=1)
                new.append(changed.pop(parts[1], parts[0]) + "  " + parts[1] if len(parts)==2 else line)
            new.extend(digest+"  "+name for name,digest in sorted(changed.items()))
            sums.write_text("\n".join(new)+"\n")
        subprocess.run(["dpkg-deb", "--root-owner-group", "-b", str(root), str(rebuilt)], check=True)
        rebuilt.replace(deb)
        print(f"Verified launcher WM_CLASS={WM_CLASS}: {deb.name}")

if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit("Pass at least one .deb")
    for arg in sys.argv[1:]:
        fix(pathlib.Path(arg))
