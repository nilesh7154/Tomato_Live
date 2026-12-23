"""Run after mvn package. Never include development logs, credentials or .env."""
from pathlib import Path
import tarfile
import hashlib

deploy = Path(__file__).resolve().parent
target = deploy.parent / "backend" / "target"
jar, = target.glob("tomato-live-backend-*.jar")
release = target / "Tomato-Live-VPS.tar.gz"
files = {name: deploy / name for name in ["Caddyfile", "compose.yaml", "deploy.sh", "README.md"]}
files["app.jar"] = jar
with tarfile.open(release, "w:gz", compresslevel=1) as bundle:
    for name, path in files.items():
        if name == "deploy.sh" and b"\r" in path.read_bytes():
            raise ValueError("Use LF line endings for deploy.sh")
        bundle.add(path, arcname=name)
with tarfile.open(release) as bundle:
    assert set(bundle.getnames()) == set(files)
    for name, path in files.items():
        with bundle.extractfile(name) as stream, path.open("rb") as original:
            assert hashlib.file_digest(stream, "sha256").digest() == hashlib.file_digest(original, "sha256").digest()
print(release)
