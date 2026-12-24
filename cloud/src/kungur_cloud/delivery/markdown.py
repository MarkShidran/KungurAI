import io
import os
import tempfile
import zipfile
from pathlib import Path

import yaml


def render(n):
    meta = {
        k: n[k]
        for k in (
            "id",
            "title",
            "tags",
            "created_at",
            "recorded_at",
            "device_name",
            "input_type",
            "duration_sec",
        )
    }
    output = (
        "---\n"
        + yaml.safe_dump(meta, allow_unicode=True, sort_keys=False)
        + "---\n\n# "
        + n["title"]
        + "\n"
    )
    if n["summary"]:
        output += "\n## Кратко\n\n" + n["summary"] + "\n"
    if n["action_items"]:
        output += "\n## Задачи\n\n"
        for a in n["action_items"]:
            output += f"- [{'x' if a['done'] else ' '}] {a['text']}\n"
    return output + "\n## Текст\n\n" + (n["transcript"] or "") + "\n"


def export(cfg, n):
    directory = Path(cfg["export_dir"])
    directory.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=directory, delete=False) as f:
        f.write(render(n).encode())
    os.replace(f.name, directory / (n["id"] + ".md"))


def archive(notes):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for n in notes:
            z.writestr(n["id"] + ".md", render(n))
    return buf.getvalue()
