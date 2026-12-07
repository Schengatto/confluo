"""Back end dei modelli: Claude con l'SDK Anthropic, gli altri con l'API Chat Completions."""

from __future__ import annotations

import logging
from dataclasses import dataclass, field
from typing import Any

import anthropic
import httpx

log = logging.getLogger(__name__)


class ProviderError(Exception):
    """Errore da mostrare all'utente nella chat."""


@dataclass
class ClaudeProvider:
    """Claude tramite l'SDK Anthropic.

    La cronologia conserva `response.content` così com'è (blocchi di thinking compresi):
    l'API richiede che la conversazione venga solo estesa, mai riscritta.
    """

    api_key: str
    model: str = "claude-opus-5-5"
    system_prompt: str | None = None
    client: anthropic.AsyncAnthropic = field(init=False)

    def __post_init__(self) -> None:
        self.client = anthropic.AsyncAnthropic(api_key=self.api_key)

    async def reply(self, history: list[dict[str, Any]]) -> tuple[str, Any]:
        kwargs: dict[str, Any] = {}
        if self.system_prompt:
            kwargs["system"] = self.system_prompt
        try:
            response = await self.client.beta.messages.create(
                model=self.model,
                max_tokens=16000,
                # Chat: effort basso basta e risponde più in fretta.
                output_config={"effort": "low"},
                # Se il modello rifiuta per una regola di sicurezza, l'API riprova con un modello di riserva.
                betas=["server-side-fallback-2026-07-01"],
                fallbacks="default",
                messages=history,
                **kwargs,
            )
        except anthropic.RateLimitError as exc:
            raise ProviderError("Limite di richieste Anthropic raggiunto, riprova tra poco.") from exc
        except anthropic.AuthenticationError as exc:
            raise ProviderError("Chiave API Anthropic non valida.") from exc
        except anthropic.APIStatusError as exc:
            log.warning("Errore API Anthropic %s: %s", exc.status_code, exc.message)
            raise ProviderError(f"Errore dell'API Anthropic ({exc.status_code}).") from exc
        except anthropic.APIConnectionError as exc:
            raise ProviderError("Impossibile raggiungere l'API Anthropic.") from exc

        if response.stop_reason == "refusal":
            raise ProviderError("Claude ha preferito non rispondere a questa richiesta.")

        text = "".join(block.text for block in response.content if block.type == "text").strip()
        return text, response.content


@dataclass
class ChatCompletionsProvider:
    """Qualsiasi server con l'API Chat Completions: OpenAI, xAI, Ollama, vLLM."""

    name: str
    base_url: str
    model: str
    api_key: str | None = None
    system_prompt: str | None = None
    client: httpx.AsyncClient = field(init=False)

    def __post_init__(self) -> None:
        headers = {"Authorization": f"Bearer {self.api_key}"} if self.api_key else {}
        self.client = httpx.AsyncClient(
            base_url=self.base_url.rstrip("/"), headers=headers, timeout=httpx.Timeout(300.0)
        )

    async def reply(self, history: list[dict[str, Any]]) -> tuple[str, Any]:
        messages = list(history)
        if self.system_prompt:
            messages.insert(0, {"role": "system", "content": self.system_prompt})
        try:
            resp = await self.client.post(
                "/chat/completions", json={"model": self.model, "messages": messages}
            )
        except httpx.HTTPError as exc:
            raise ProviderError(f"Impossibile raggiungere {self.name}.") from exc
        if resp.status_code >= 400:
            log.warning("Errore %s %s: %s", self.name, resp.status_code, resp.text[:500])
            raise ProviderError(f"Errore da {self.name} ({resp.status_code}).")
        text = (resp.json()["choices"][0]["message"].get("content") or "").strip()
        return text, text
