import json

import httpx

from . import check_key


def complete(cfg, text):
    if cfg["provider"] == "disabled":
        return "{}"
    check_key(cfg)
    system = (
        cfg["system_prompt"]
        + ' Return only JSON: {"title":"...", "summary":"...", "tags":["..."], "action_items":[{"text":"...", "done":false}]}'
    )
    payload = dict(model=cfg["model"], messages=[dict(role="user", content=text)])
    base = cfg["base_url"].rstrip("/")
    key = cfg["api_key"]
    if cfg["provider"] == "anthropic":
        payload.update(system=system, max_tokens=2048)
        headers = {"x-api-key": key, "anthropic-version": "2023-06-01"}
        url = base + "/messages"
    else:
        payload["messages"].insert(0, dict(role="system", content=system))
        headers = {"Authorization": "Bearer " + key} if key else {}
        url = base + "/chat/completions"
    res = httpx.post(url, headers=headers, json=payload, timeout=180)
    res.raise_for_status()
    try:
        obj = res.json()
        content = (
            obj["content"][0]["text"]
            if cfg["provider"] == "anthropic"
            else obj["choices"][0]["message"]["content"]
        )
        return content if isinstance(content, str) else "{}"
    except (ValueError, KeyError, TypeError, IndexError):
        return "{}"


def parse(raw, text):
    try:
        obj = json.loads(raw[raw.index("{") : raw.rindex("}") + 1])
        if not isinstance(obj, dict):
            raise ValueError
    except (ValueError, TypeError, AttributeError):
        obj = {}

    def strings(k):
        v = obj.get(k)
        return v if isinstance(v, list) else []

    actions = []
    for item in strings("action_items"):
        if isinstance(item, str):
            item = {"text": item}
        if isinstance(item, dict) and isinstance(item.get("text"), str):
            actions.append(dict(text=item["text"], done=item.get("done") is True))
    return dict(
        title=obj.get("title")
        if isinstance(obj.get("title"), str) and obj["title"]
        else text.strip()[:80] or "Untitled",
        summary=obj.get("summary") if isinstance(obj.get("summary"), str) else "",
        tags=[x for x in strings("tags") if isinstance(x, str)],
        action_items=actions,
    )
