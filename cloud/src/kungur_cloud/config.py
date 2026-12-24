import json
import os
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from fastapi import HTTPException

from .db import db, root


def settings(patch=None):
    base = "https://api.openai.com/v1"
    values = dict(
        public_url="http://localhost:8080",
        timezone="UTC",
        asr=dict(
            provider="openai_compatible",
            base_url=base,
            model="whisper-1",
            language="ru",
            api_key="",
        ),
        llm=dict(
            provider="disabled",
            base_url=base,
            model="gpt-4o-mini",
            system_prompt="Summarize in the original language.",
            api_key="",
        ),
        telegram=dict(enabled=False, chat_id="", include_transcript=True, bot_token=""),
        markdown_export=dict(enabled=True, export_dir=str(root() / "exports")),
    )
    with db(patch is not None) as c:
        saved = dict(c.execute("SELECT key,value FROM app_settings"))
        for section, default in values.items():
            nested = isinstance(default, dict)
            fields = default if nested else {section: default}
            changes = patch.get(section, {}) if nested and patch else patch or {}
            if not isinstance(changes, dict):
                raise HTTPException(422, "invalid settings")
            for key, d in fields.items():
                name = section + "." + key if nested else section
                v = os.getenv("KUNGUR_" + name.upper().replace(".", "_"), d)
                if isinstance(d, bool):
                    v = str(v).lower() in ("true", "1", "yes")
                if name in saved:
                    v = json.loads(saved[name])
                clear = (
                    key in ("api_key", "bot_token")
                    and changes.get("clear_" + key) is True
                )
                if clear or (
                    key in changes
                    and not (key in ("api_key", "bot_token") and not changes[key])
                ):
                    v = "" if clear else changes[key]
                    if type(v) is not type(d):
                        raise HTTPException(422, "invalid " + name)
                    c.execute(
                        "INSERT OR REPLACE INTO app_settings VALUES(?,?)",
                        (name, json.dumps(v)),
                    )
                fields[key] = v
            if not nested:
                values[section] = fields[section]
        try:
            ZoneInfo(values["timezone"])
        except (ValueError, ZoneInfoNotFoundError):
            raise HTTPException(422, "invalid timezone")
        if values["asr"]["provider"] not in (
            "openai_compatible",
            "openrouter",
            "faster_whisper",
        ) or values["llm"]["provider"] not in (
            "openai_compatible",
            "anthropic",
            "disabled",
        ):
            raise HTTPException(422, "invalid provider")
    if values["asr"]["provider"] == "openrouter":
        if values["asr"]["model"] == "whisper-1":
            values["asr"]["model"] = "elevenlabs/scribe-v2"
        if values["asr"]["base_url"] == base:
            values["asr"]["base_url"] = "https://openrouter.ai/api/v1"
    if values["llm"]["provider"] == "anthropic" and values["llm"]["base_url"] == base:
        values["llm"]["base_url"] = "https://api.anthropic.com/v1"
    return values


def masked(values):
    for section, key in (
        ("asr", "api_key"),
        ("llm", "api_key"),
        ("telegram", "bot_token"),
    ):
        v = values[section].pop(key)
        values[section]["has_" + key] = bool(v)
        values[section][key + "_preview"] = (
            "••••" + (v[-4:] if len(v) > 8 else "") if v else ""
        )
    return values
