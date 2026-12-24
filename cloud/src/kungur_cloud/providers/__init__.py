from urllib.parse import urlsplit


class ProviderConfigurationError(Exception):
    """Only public, non-sensitive configuration hints belong here."""


def check_key(cfg):
    host = urlsplit(cfg["base_url"]).hostname
    if not cfg["api_key"] and host in {
        "api.openai.com",
        "api.groq.com",
        "openrouter.ai",
        "api.anthropic.com",
    }:
        raise ProviderConfigurationError("Configure the provider API key first")
