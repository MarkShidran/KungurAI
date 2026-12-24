import httpx


def send(cfg, n):
    text = n["title"] + "\n\n" + n["summary"]
    if cfg["include_transcript"]:
        text += "\n\n" + (n["transcript"] or "")
    res = httpx.post(
        "https://api.telegram.org/bot" + cfg["bot_token"] + "/sendMessage",
        json=dict(
            chat_id=cfg["chat_id"],
            text=text.strip()[:4000] or "KungurAI",
            disable_web_page_preview=True,
        ),
        timeout=30,
    )
    res.raise_for_status()
    if not res.json().get("ok"):
        raise ValueError("telegram failed")
