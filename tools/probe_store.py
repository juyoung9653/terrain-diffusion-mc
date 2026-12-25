"""Select the restoration store without changing the workspace of a fixture."""
from pathlib import Path
import re

from probe_storage import _regular, _root


def _project(root: Path) -> bool:
    settings = _regular(root / 'settings.gradle', root)
    tool = _regular(root / 'tools/probe_storage.py', root)
    if not settings.is_file() or not tool.is_file():
        return False
    if settings.stat().st_nlink != 1 or tool.stat().st_nlink != 1:
        raise ValueError('hardlinked project marker')
    return bool(re.search(r'''(?m)^\s*rootProject\.name\s*=\s*['"]terrain-diffusion-mc['"]\s*$''',
                          settings.read_text(encoding='utf-8-sig')))


def store_root(root: Path) -> Path:
    """Only a direct build/<name>-release checkout may use its enclosing project."""
    root = _root(root)
    if root.parent.name == 'build' and re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]*-release', root.name):
        owner = root.parent.parent
        if _project(root) and _project(owner):
            return owner
    return root


def object_path(root: Path, pool: str, digest: str, *, write: bool = False) -> Path:
    """Only a missing shared object permits local fallback. Callers verify content."""
    if (pool not in ('models', 'chunk-profile-onnx-cache', 'runtime-objects')
            or not isinstance(digest, str) or not re.fullmatch('[0-9a-f]{64}', digest)):
        raise ValueError('invalid restoration object')
    name = digest if pool == 'runtime-objects' else digest + '.onnx'
    relative = Path('build/probe-inputs') / pool / name
    owner = store_root(root)
    path = _regular(owner / relative, owner)
    if not write and owner != root and not path.exists():
        local = _regular(root / relative, root)
        if local.exists():
            return local
    return path
