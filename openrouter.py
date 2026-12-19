"""
OpenRouter client for The Unwritten.

Pure Python (urllib + certifi) so it works under python-for-android
without extra native recipes. No Kivy imports: this module is testable
on a desktop.

Features
- Free-model discovery (/api/v1/models), cached, with a blocklist
- Per-role fallback chains (if one model fails, the next one writes)
- Error classification: bad key, out of credits, daily quota, per-minute
  rate limit, upstream overload, dead/renamed model, timeouts, offline,
  moderation, empty or garbled replies
- A local daily call budget (default 1000) that resets at 00:00 UTC,
  the same time OpenRouter resets free-model limits
"""

import json
import os
import socket
import ssl
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone

API_BASE = "https://openrouter.ai/api/v1"
APP_URL = "https://spyderrex.com"
APP_TITLE = "The Unwritten"

# Families skipped during discovery (gave trouble in past pipelines).
BLOCKLIST = ("gemma", "nemotron")

# Ranking hints: substrings that, if present in a model id, push it up.
PREFERENCE = (
    "deepseek-chat", "deepseek-v3", "deepseek-r1", "llama-3.3-70b",
    "llama-4-maverick", "qwen3-235b", "kimi", "glm", "gpt-oss-120b",
    "mistral-small", "qwen3", "hermes", "llama", "mistral", "deepseek",
)

# Used only if discovery has never succeeded (first launch offline).
FALLBACK_MODELS = [
    "deepseek/deepseek-chat-v3-0324:free",
    "meta-llama/llama-3.3-70b-instruct:free",
    "qwen/qwen3-235b-a22b:free",
    "mistralai/mistral-small-3.2-24b-instruct:free",
    "z-ai/glm-4.5-air:free",
    "openai/gpt-oss-20b:free",
]


def _ssl_context():
    try:
        import certifi
        return ssl.create_default_context(cafile=certifi.where())
    except Exception:
        return ssl.create_default_context()


SSL_CTX = _ssl_context()


class ORError(Exception):
    """kind is one of: auth, credits, quota, budget, rate, network, model,
    server, content, moderation, cancelled, unknown."""

    FATAL = ("auth", "credits", "quota", "budget", "cancelled")

    def __init__(self, kind, message, detail=""):
        super().__init__(message)
        self.kind = kind
        self.message = message
        self.detail = detail

    @property
    def fatal(self):
        return self.kind in self.FATAL


FRIENDLY = {
    "auth": "OpenRouter rejected the API key. Check it in Settings.",
    "credits": "OpenRouter says the account needs credits (402).",
    "quota": "OpenRouter's daily free-model limit is used up. It resets at 6 pm Central (midnight UTC).",
    "budget": "You've reached your daily call limit set in Settings. It resets at 6 pm Central (midnight UTC).",
    "rate": "The free models are busy right now. Wait a minute and try again.",
    "network": "Couldn't reach OpenRouter. Check your connection and try again.",
    "model": "None of the chosen models answered. Try Refresh models in Settings.",
    "server": "OpenRouter's servers had a problem. Try again in a moment.",
    "content": "The models replied with nothing usable. Try again.",
    "moderation": "A model refused that request. Try a different action.",
    "cancelled": "Cancelled.",
    "unknown": "Something unexpected went wrong. Try again.",
}


# ---------------------------------------------------------------- budget
class UsageTracker:
    """Counts requests per UTC day and stores them on disk."""

    def __init__(self, path, limit=1000):
        self.path = path
        self.limit = int(limit)
        self._lock = threading.Lock()
        self._data = {"date": self._today(), "count": 0}
        self._load()

    @staticmethod
    def _today():
        return datetime.now(timezone.utc).strftime("%Y-%m-%d")

    def _load(self):
        try:
            with open(self.path, "r", encoding="utf-8") as f:
                d = json.load(f)
            if isinstance(d, dict) and "date" in d and "count" in d:
                self._data = {"date": str(d["date"]), "count": int(d["count"])}
        except Exception:
            pass
        self._roll()

    def _roll(self):
        if self._data["date"] != self._today():
            self._data = {"date": self._today(), "count": 0}

    def _save(self):
        try:
            tmp = self.path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(self._data, f)
            os.replace(tmp, self.path)
        except Exception:
            pass

    @property
    def used(self):
        with self._lock:
            self._roll()
            return self._data["count"]

    @property
    def remaining(self):
        return max(0, self.limit - self.used)

    def check(self, need=1):
        if self.remaining < need:
            raise ORError("budget", FRIENDLY["budget"])

    def add(self, n=1):
        with self._lock:
            self._roll()
            self._data["count"] += n
            self._save()

    def mark_exhausted(self):
        """Server said the daily quota is gone: sync local count to limit."""
        with self._lock:
            self._roll()
            self._data["count"] = max(self._data["count"], self.limit)
            self._save()


# ---------------------------------------------------------------- client
class OpenRouterClient:
    def __init__(self, api_key="", usage=None, timeout=75):
        self.api_key = (api_key or "").strip()
        self.usage = usage
        self.timeout = timeout
        self.dead_models = {}      # model -> time it failed hard
        self.cooldown = {}         # model -> time until which to skip it
        self.last_model = ""

    # ----- low level
    def _headers(self, auth=True):
        h = {
            "Content-Type": "application/json",
            "HTTP-Referer": APP_URL,
            "X-Title": APP_TITLE,
            "User-Agent": "TheUnwritten/1.0 (Kivy; Android)",
        }
        if auth:
            h["Authorization"] = "Bearer " + self.api_key
        return h

    def _request(self, method, path, body=None, auth=True, timeout=None):
        url = API_BASE + path
        data = json.dumps(body).encode("utf-8") if body is not None else None
        req = urllib.request.Request(url, data=data, method=method,
                                     headers=self._headers(auth))
        try:
            with urllib.request.urlopen(req, timeout=timeout or self.timeout,
                                        context=SSL_CTX) as resp:
                raw = resp.read().decode("utf-8", "replace")
                return resp.status, raw, dict(resp.headers)
        except urllib.error.HTTPError as e:
            try:
                raw = e.read().decode("utf-8", "replace")
            except Exception:
                raw = ""
            return e.code, raw, dict(e.headers or {})
        except (socket.timeout, TimeoutError):
            raise ORError("network", "The model took too long to answer.", "timeout")
        except urllib.error.URLError as e:
            reason = getattr(e, "reason", e)
            if isinstance(reason, (socket.timeout, TimeoutError)):
                raise ORError("network", "The model took too long to answer.", "timeout")
            raise ORError("network", FRIENDLY["network"], str(reason))
        except (ConnectionError, OSError) as e:
            raise ORError("network", FRIENDLY["network"], str(e))

    @staticmethod
    def _error_text(raw):
        try:
            d = json.loads(raw)
            err = d.get("error", d)
            if isinstance(err, dict):
                msg = str(err.get("message", ""))
                meta = err.get("metadata") or {}
                if isinstance(meta, dict) and meta.get("raw"):
                    msg += " | " + str(meta.get("raw"))[:300]
                return msg
            return str(err)
        except Exception:
            return (raw or "")[:300]

    def classify(self, status, raw, headers=None):
        """Turn an HTTP status + body into an ORError."""
        text = self._error_text(raw)
        low = text.lower()
        if status == 401:
            return ORError("auth", FRIENDLY["auth"], text)
        if status == 402:
            return ORError("credits", FRIENDLY["credits"], text)
        if status == 403:
            return ORError("moderation", FRIENDLY["moderation"], text)
        if status == 429:
            if "per-day" in low or "per day" in low or "daily" in low:
                return ORError("quota", FRIENDLY["quota"], text)
            return ORError("rate", FRIENDLY["rate"], text)
        if status in (400, 404, 410, 422):
            if "context" in low and ("length" in low or "too long" in low):
                return ORError("content", "The story got too long for that model.", text)
            return ORError("model", FRIENDLY["model"], text)
        if status in (408,):
            return ORError("network", "The model took too long to answer.", text)
        if status >= 500:
            return ORError("server", FRIENDLY["server"], text)
        return ORError("unknown", FRIENDLY["unknown"], "HTTP %s %s" % (status, text))

    # ----- public
    def check_key(self):
        """GET /key. Returns a dict with label/usage/limit/free tier info.
        Does not count against the completion budget."""
        if not self.api_key:
            raise ORError("auth", "No API key set yet.")
        status, raw, headers = self._request("GET", "/key", timeout=25)
        if status != 200:
            raise self.classify(status, raw, headers)
        try:
            return json.loads(raw).get("data", {}) or {}
        except Exception:
            raise ORError("unknown", "Unexpected reply from OpenRouter.", raw[:200])

    def list_free_models(self):
        """Return a ranked list of free model ids (blocklist removed)."""
        status, raw, headers = self._request("GET", "/models", auth=False, timeout=30)
        if status != 200:
            raise self.classify(status, raw, headers)
        try:
            items = json.loads(raw).get("data", [])
        except Exception:
            raise ORError("unknown", "Couldn't read the model list.", raw[:200])
        found = []
        for m in items:
            mid = str(m.get("id", ""))
            if not mid:
                continue
            pricing = m.get("pricing") or {}
            free = mid.endswith(":free") or (
                str(pricing.get("prompt", "1")) in ("0", "0.0")
                and str(pricing.get("completion", "1")) in ("0", "0.0"))
            if not free:
                continue
            low = mid.lower()
            if any(b in low for b in BLOCKLIST):
                continue
            # text in, text out only
            arch = m.get("architecture") or {}
            outs = arch.get("output_modalities") or ["text"]
            if "text" not in outs:
                continue
            ctx = int(m.get("context_length") or 0)
            if ctx and ctx < 8000:
                continue
            found.append((mid, ctx))
        return rank_models([f[0] for f in found], {f[0]: f[1] for f in found})

    def chat(self, messages, chain, max_tokens=1000, temperature=0.9,
             on_status=None, cancel=None, max_models=4, max_attempts=6):
        """Send a chat request, falling back through `chain`.
        Returns (text, model_id). Raises ORError."""
        if not self.api_key:
            raise ORError("auth", "Add your OpenRouter API key in Settings first.")
        chain = [m for m in dict.fromkeys(chain) if m]
        if not chain:
            raise ORError("model", "No models configured. Open Settings and tap Refresh models.")

        now = time.time()
        usable = [m for m in chain
                  if self.dead_models.get(m, 0) < now - 1800
                  and self.cooldown.get(m, 0) < now]
        if not usable:               # everything is cooling down: try anyway
            usable = chain[:]
        usable = usable[:max_models]

        attempts = 0
        last_err = None
        rate_hits = 0
        for i, model in enumerate(usable):
            tries_for_model = 2
            for t in range(tries_for_model):
                if cancel is not None and cancel.is_set():
                    raise ORError("cancelled", FRIENDLY["cancelled"])
                if attempts >= max_attempts:
                    break
                if self.usage is not None:
                    self.usage.check()
                attempts += 1
                body = {
                    "model": model,
                    "messages": messages,
                    "max_tokens": max_tokens,
                    "temperature": temperature,
                }
                try:
                    status, raw, headers = self._request("POST", "/chat/completions", body)
                except ORError as e:
                    if self.usage is not None:
                        self.usage.add()
                    last_err = e
                    if on_status:
                        on_status("Connection trouble... retrying")
                    if e.detail == "timeout":
                        break        # slow model: move to the next one
                    time.sleep(1.5)
                    continue
                if self.usage is not None:
                    self.usage.add()

                if status == 200:
                    text, err = self._extract(raw)
                    if err is None:
                        self.last_model = model
                        return text, model
                    last_err = err
                    if err.kind == "rate":
                        self.cooldown[model] = time.time() + 60
                    break            # empty/garbled -> next model

                err = self.classify(status, raw, headers)
                last_err = err
                if err.kind == "quota" and self.usage is not None:
                    self.usage.mark_exhausted()
                if err.fatal or err.kind == "moderation":
                    raise err
                if err.kind == "model":
                    self.dead_models[model] = time.time()
                    break
                if err.kind == "rate":
                    rate_hits += 1
                    self.cooldown[model] = time.time() + 60
                    wait = self._retry_after(headers)
                    if rate_hits >= 2 and wait and wait <= 20:
                        if on_status:
                            on_status("Free models are busy... waiting %ds" % int(wait))
                        self._sleep(wait, cancel)
                    break
                if err.kind in ("server", "content"):
                    break
                time.sleep(1.0)

            if on_status and i + 1 < len(usable):
                on_status("A voice faltered... another takes up the pen")

        if last_err is None:
            last_err = ORError("model", FRIENDLY["model"])
        raise last_err

    @staticmethod
    def _sleep(seconds, cancel):
        end = time.time() + seconds
        while time.time() < end:
            if cancel is not None and cancel.is_set():
                raise ORError("cancelled", FRIENDLY["cancelled"])
            time.sleep(0.25)

    @staticmethod
    def _retry_after(headers):
        if not headers:
            return None
        h = {k.lower(): v for k, v in headers.items()}
        try:
            if "retry-after" in h:
                return max(1.0, float(h["retry-after"]))
            if "x-ratelimit-reset" in h:
                reset_ms = float(h["x-ratelimit-reset"])
                wait = reset_ms / 1000.0 - time.time()
                return max(1.0, wait) if wait < 120 else None
        except Exception:
            return None
        return None

    def _extract(self, raw):
        """Pull text from a 200 reply. OpenRouter can embed errors in 200s."""
        try:
            d = json.loads(raw)
        except Exception:
            return None, ORError("content", FRIENDLY["content"], raw[:200])
        if isinstance(d, dict) and d.get("error"):
            err = d["error"]
            code = err.get("code") if isinstance(err, dict) else None
            try:
                code = int(code)
            except Exception:
                code = 500
            return None, self.classify(code, json.dumps(d))
        try:
            choice = d["choices"][0]
            if choice.get("error"):
                return None, ORError("server", FRIENDLY["server"], str(choice["error"])[:200])
            msg = choice.get("message") or {}
            text = msg.get("content") or ""
            if isinstance(text, list):   # some providers return parts
                text = "".join(p.get("text", "") for p in text if isinstance(p, dict))
            text = str(text).strip()
        except Exception:
            return None, ORError("content", FRIENDLY["content"], raw[:200])
        if not text:
            return None, ORError("content", FRIENDLY["content"], "empty reply")
        return text, None


def rank_models(ids, ctx=None):
    ctx = ctx or {}

    def score(mid):
        low = mid.lower()
        for i, p in enumerate(PREFERENCE):
            if p in low:
                return (i, -ctx.get(mid, 0))
        return (len(PREFERENCE), -ctx.get(mid, 0))

    return sorted(dict.fromkeys(ids), key=score)


def family(mid):
    """'meta-llama/llama-3.3-70b-instruct:free' -> 'meta-llama'"""
    return mid.split("/")[0] if "/" in mid else mid


def assign_roles(models):
    """Pick three different model families for the three voices."""
    roles = {"narrator": "", "editor": "", "archivist": ""}
    used = set()
    for role in ("narrator", "editor", "archivist"):
        for m in models:
            if family(m) not in used:
                roles[role] = m
                used.add(family(m))
                break
        else:
            roles[role] = models[0] if models else ""
    return roles
