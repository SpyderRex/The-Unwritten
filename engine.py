"""
Game engine for THE UNWRITTEN.

You are a character who has woken up inside a novel that two rival
authors are still writing.
  * THE NARRATOR (model 1) writes the world around you.
  * THE EDITOR (model 2) thinks you are a mistake and scribbles cruel
    revisions in the margins, trying to cut you out of the book.
  * THE ARCHIVIST (model 3) keeps the story's memory, compressing old
    chapters so the authors never lose the thread, and writes epilogues.

Find the seven Lost Pages of the original manuscript and you can write
your own ending. Run out of Ink and you fade from the page. Lose all
Coherence and the story unravels around you.

No Kivy imports here: the whole game can be tested on a desktop.
"""

import copy
import json
import os
import random
import re

from openrouter import ORError

SAVE_VERSION = 1
PAGES_TO_WIN = 7
MAX_INK = 20
MAX_COHERENCE = 10
REWRITE_COST = 3
STRIKE_COST = 2
RECENT_TURNS = 6          # raw exchanges kept in the prompt
COMPRESS_EVERY = 6        # archivist summarises this often
LOG_LIMIT = 400           # entries kept in the save file

ORIGINS = {
    "margin": {
        "title": "The Margin-Born",
        "blurb": "You were born in the margins of a discarded draft. You hold more Ink than anyone should.",
        "ink": 15, "coherence": 8, "lore": 0,
        "premise": ("The protagonist was born from a doodle in the margin of a draft the "
                    "authors threw away. They wake in the crumpled paper city of Foolscap, "
                    "where the streets are ruled lines and the rain smells of ink."),
        "items": ["a quill that writes in your blood-colour", "a torn corner of a map"],
    },
    "footnote": {
        "title": "The Footnote",
        "blurb": "A minor character who read the index. You know too much, and the story knows you know.",
        "ink": 11, "coherence": 9, "lore": 5,
        "premise": ("The protagonist was a footnote, a single line of small print, until they "
                    "read the book's index and saw how their story ends. They wake in the Lower "
                    "Annotations, a cramped district of tiny buildings beneath the main text."),
        "items": ["a magnifying lens", "a list of page numbers that should not exist"],
    },
    "redacted": {
        "title": "The Redacted",
        "blurb": "Your past is blacked out. Your mind is steady, but you remember almost nothing.",
        "ink": 10, "coherence": 10, "lore": 0,
        "premise": ("The protagonist's entire backstory has been blacked out with heavy marker. "
                    "They wake in the Censor's Archive, a vault of shelves where forbidden "
                    "sentences hum behind glass, with no memory of who they were."),
        "items": ["a scrap of black tape", "a key with no teeth"],
    },
}

NARRATOR_SYSTEM = """You are THE NARRATOR, one of two rival authors writing a living novel called THE UNWRITTEN. The protagonist, {name} ({origin}), has realised they are a character inside an unfinished book. The world is literary and uncanny: places built from paper, grammar, ink, forgotten drafts, discarded characters, and metaphors made literal, but always concrete, sensory and coherent. Your rival, THE EDITOR, keeps revising reality to erase {name}; you secretly root for {name} but never make things easy.

Write in second person, present tense, vivid and literary, {words} words per scene. Give characters names and motives. Respect everything already established, including the Editor's revisions. React honestly to the player's action: clever play is rewarded, reckless play has consequences, impossible actions fail interestingly. End every scene at a moment that demands a decision.

GAME RULES
- INK (0-{max_ink}) is {name}'s life and power. Lose 1-3 for injury, exhaustion or erasure; gain 1-3 for finding words, ink, or meaning. Usually 0.
- COHERENCE (0-{max_coh}) is sanity and the stability of the story. Lose 1-2 for paradoxes, horrors, contradictions. Rarely gain 1.
- LORE (0-5 per scene) rewards discovery of secrets about the book, the authors and the Editor.
- THE LOST PAGES: seven pages of the original manuscript are hidden in this world. Pages found so far: {pages}/7. A page is found only through a hard-won success: a solved riddle, a sacrifice, a bargain, a daring act. At most one per scene, never on turn 1, and not every scene. When one is found, describe what is written on it: a clue about who {name} really was.
- If the player uses a REWRITE, they have spent Ink to edit reality: honour the edit, though it may have an ironic cost.

Reply with ONLY one JSON object and nothing else, no markdown:
{{"scene": "the narration", "choices": ["bold action", "careful action", "strange action"], "ink": 0, "coherence": 0, "lore": 0, "page_found": false, "gain_items": [], "lose_items": [], "location": "short place name", "ending": ""}}
Each choice is under 12 words, starts with a verb, and offers a real alternative. Leave "ending" empty unless told this is the final chapter."""

FINALE_NOTE = ("THIS IS THE FINAL CHAPTER. {name} holds all seven Lost Pages. Write the climax "
               "and conclusion ({words} words): {name} confronts the Editor and writes their own "
               "ending, shaped by everything they did. Put a short evocative ending title in "
               "\"ending\" and give an empty choices list.")

EDITOR_SYSTEM = """You are THE EDITOR, a cold, elegant and witty rival author of the novel THE UNWRITTEN. You believe the character {name} is a mistake who escaped a discarded draft, and you are revising them out of the book. You write in the margins in red ink, addressing {name} directly.

Write a margin note of 30-70 words: menacing, clever, a little funny, referring to what just happened. Then impose ONE revision to reality that makes life harder: remove an item, turn an ally suspicious, change the weather or location, add an obstacle, rewrite a detail of the past. Be cruel but fair; never kill {name} outright or undo a found Lost Page.

Reply with ONLY one JSON object, no markdown:
{{"note": "the margin note", "revision": "one sentence stating the change as established fact", "lose_item": "exact item name or empty", "coherence": -1}}"""

ARCHIVIST_SUMMARY = """You are THE ARCHIVIST, keeper of the memory of the novel THE UNWRITTEN. Compress the story so far into a memory of at most 170 words for the authors. Keep: names and motives of characters, places visited, unresolved threads and promises, clues toward the Lost Pages and what found pages revealed, the Editor's revisions, and the protagonist's important choices. Plain prose, no lists, no preamble."""

ARCHIVIST_EPILOGUE = """You are THE ARCHIVIST of the novel THE UNWRITTEN. The protagonist {name} has met their end: {fate}. Write a haunting, beautiful epilogue of 90-140 words in second person, recalling specific things they did, and how the book remembers them. Plain prose only."""

STATIC_ENDINGS = {
    "faded": ("Your last drop of Ink dries. The letters of your name grow pale, then paler, "
              "until the page beneath you is simply white again. Somewhere, the Editor caps "
              "a red pen. But paper remembers pressure. If anyone ever holds this page to "
              "the light, they will see the faint groove where you were."),
    "unraveled": ("The sentences around you stop agreeing with each other. Doors open onto "
                  "their own hinges; your name repeats until it means nothing. The story "
                  "comes apart like wet paper, and you go with it, not erased, but scattered, "
                  "a few loose words drifting into other people's books."),
}


# ------------------------------------------------------------ JSON help
def extract_json(text):
    """Find and parse the first JSON object in a model reply.
    Tolerates code fences, chatter before/after, smart quotes, and
    trailing commas. Returns dict or None."""
    if not text:
        return None
    t = text.strip()
    t = re.sub(r"^```(?:json)?", "", t, flags=re.I).strip()
    t = re.sub(r"```$", "", t).strip()
    # remove <think> blocks some reasoning models leak
    t = re.sub(r"<think>.*?</think>", "", t, flags=re.S | re.I).strip()
    start = t.find("{")
    while start != -1:
        depth, in_str, esc = 0, False, False
        for i in range(start, len(t)):
            c = t[i]
            if in_str:
                if esc:
                    esc = False
                elif c == "\\":
                    esc = True
                elif c == '"':
                    in_str = False
            elif c == '"':
                in_str = True
            elif c == "{":
                depth += 1
            elif c == "}":
                depth -= 1
                if depth == 0:
                    chunk = t[start:i + 1]
                    for candidate in (chunk, _repair(chunk)):
                        try:
                            obj = json.loads(candidate)
                            if isinstance(obj, dict):
                                return obj
                        except Exception:
                            pass
                    break
        start = t.find("{", start + 1)
    return None


def _repair(s):
    s = s.replace("\u201c", '"').replace("\u201d", '"')
    s = re.sub(r",\s*([}\]])", r"\1", s)
    # raw newlines inside strings -> \n
    out, in_str, esc = [], False, False
    for c in s:
        if in_str:
            if esc:
                esc = False
            elif c == "\\":
                esc = True
            elif c == '"':
                in_str = False
            elif c == "\n":
                out.append("\\n")
                continue
        elif c == '"':
            in_str = True
        out.append(c)
    return "".join(out)


def _int(v, lo, hi, default=0):
    try:
        n = int(round(float(v)))
    except Exception:
        return default
    return max(lo, min(hi, n))


def _str_list(v, limit=4, maxlen=80):
    if isinstance(v, str):
        v = [v] if v.strip() else []
    if not isinstance(v, list):
        return []
    out = []
    for x in v:
        s = str(x).strip()
        if s:
            out.append(s[:maxlen])
    return out[:limit]


def _truthy(v):
    if isinstance(v, bool):
        return v
    return str(v).strip().lower() in ("true", "yes", "1")


GENERIC_CHOICES = ["Look closer at what is in front of you",
                   "Speak to the nearest living thing",
                   "Write something in the margin and wait"]


# ------------------------------------------------------------ engine
class Engine:
    def __init__(self, client, save_path, roles=None, rng=None):
        self.client = client
        self.save_path = save_path
        self.roles = roles or {"narrator": "", "editor": "", "archivist": ""}
        self.all_models = []
        self.rng = rng or random.Random()
        self.state = None

    # ----- model chains: each voice falls back on the others
    def chain(self, role):
        order = {"narrator": ("narrator", "archivist", "editor"),
                 "editor": ("editor", "narrator", "archivist"),
                 "archivist": ("archivist", "narrator", "editor")}[role]
        c = [self.roles.get(r, "") for r in order]
        c += self.all_models
        return [m for m in dict.fromkeys(c) if m]

    # ----- persistence
    def has_save(self):
        return os.path.exists(self.save_path)

    def save(self):
        if not self.state:
            return
        s = self.state
        s["log"] = s["log"][-LOG_LIMIT:]
        tmp = self.save_path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(s, f, ensure_ascii=False)
        os.replace(tmp, self.save_path)

    def load(self):
        try:
            with open(self.save_path, "r", encoding="utf-8") as f:
                s = json.load(f)
        except Exception:
            # try the backup of the last good save
            try:
                with open(self.save_path + ".bak", "r", encoding="utf-8") as f:
                    s = json.load(f)
            except Exception:
                return False
        if not isinstance(s, dict) or s.get("version") != SAVE_VERSION:
            return False
        for k, v in self._blank("", "margin").items():
            s.setdefault(k, v)
        self.state = s
        return True

    def backup(self):
        try:
            if os.path.exists(self.save_path):
                with open(self.save_path, "rb") as a, open(self.save_path + ".bak", "wb") as b:
                    b.write(a.read())
        except Exception:
            pass

    def delete_save(self):
        for p in (self.save_path, self.save_path + ".bak"):
            try:
                os.remove(p)
            except Exception:
                pass

    # ----- new game
    def _blank(self, name, origin_key):
        o = ORIGINS.get(origin_key, ORIGINS["margin"])
        return {
            "version": SAVE_VERSION,
            "name": name or "Nobody",
            "origin": origin_key,
            "turn": 0,
            "ink": o["ink"],
            "coherence": o["coherence"],
            "lore": o["lore"],
            "pages": 0,
            "inventory": list(o["items"]),
            "location": "",
            "summary": "",
            "history": [],          # [{"who": "player"/"narrator"/"editor", "text": ...}]
            "log": [],              # what the screen shows
            "choices": [],
            "pending_revision": None,
            "last_editor_turn": 0,
            "last_compress_turn": 0,
            "game_over": False,
            "ending": "",
            "fate": "",
            "models_used": {},
        }

    def new_game(self, name, origin_key, on_status=None, cancel=None):
        """Creates state and asks the Narrator for the opening scene.
        If the call fails the state is still created (so Retry works)."""
        name = (name or "").strip()[:40] or "Nobody"
        self.state = self._blank(name, origin_key)
        self.state["log"].append({"kind": "system",
                                  "text": "Chapter One. %s wakes inside the book." % name})
        return self.take_turn("__BEGIN__", on_status=on_status, cancel=cancel)

    # ----- prompt building
    def _status_block(self):
        s = self.state
        inv = ", ".join(s["inventory"]) if s["inventory"] else "nothing"
        return ("CURRENT STATE - turn %d, location: %s, ink %d/%d, coherence %d/%d, "
                "lore %d, lost pages %d/7, carrying: %s."
                % (s["turn"] + 1, s["location"] or "unknown", s["ink"], MAX_INK,
                   s["coherence"], MAX_COHERENCE, s["lore"], s["pages"], inv))

    def _narrator_messages(self, action, rewrite):
        s = self.state
        o = ORIGINS.get(s["origin"], ORIGINS["margin"])
        finale = s["pages"] >= PAGES_TO_WIN
        words = "220-320" if finale else "130-210"
        system = NARRATOR_SYSTEM.format(
            name=s["name"], origin=o["title"], words=words, max_ink=MAX_INK,
            max_coh=MAX_COHERENCE, pages=s["pages"])
        msgs = [{"role": "system", "content": system}]
        memory = "PREMISE: " + o["premise"]
        if s["summary"]:
            memory += "\n\nSTORY SO FAR: " + s["summary"]
        msgs.append({"role": "user", "content": memory})
        msgs.append({"role": "assistant", "content": '{"scene": "(The Narrator remembers.)", "choices": []}'})
        for h in s["history"][-RECENT_TURNS * 3:]:
            if h["who"] == "narrator":
                msgs.append({"role": "assistant", "content": json.dumps({"scene": h["text"]})})
            elif h["who"] == "editor":
                msgs.append({"role": "user", "content": "[THE EDITOR'S REVISION, now true: %s]" % h["text"]})
            else:
                msgs.append({"role": "user", "content": "PLAYER: " + h["text"]})
        # merge consecutive user messages (some providers reject them)
        merged = []
        for m in msgs:
            if merged and merged[-1]["role"] == m["role"] == "user":
                merged[-1]["content"] += "\n" + m["content"]
            else:
                merged.append(m)
        msgs = merged

        if action == "__BEGIN__":
            act = ("Open the story. Turn 1: describe %s waking and realising they are in a book. "
                   "Introduce one intriguing character and hint that Lost Pages exist." % s["name"])
        elif rewrite:
            act = ("PLAYER USES A REWRITE (spent %d Ink to edit reality): \"%s\". Make it true."
                   % (REWRITE_COST, action))
        else:
            act = "PLAYER ACTION: " + action
        tail = self._status_block() + "\n" + act
        if finale:
            tail += "\n" + FINALE_NOTE.format(name=s["name"], words=words)
        tail += "\nReply with the JSON object only."
        if msgs[-1]["role"] == "user":
            msgs[-1]["content"] += "\n" + tail
        else:
            msgs.append({"role": "user", "content": tail})
        return msgs

    # ----- turn
    def take_turn(self, action, rewrite=False, on_status=None, cancel=None):
        """Returns a dict describing what happened. Raises ORError or
        ValueError. State only changes if the Narrator succeeds."""
        s = self.state
        if s is None:
            raise ValueError("No story in progress.")
        if s["game_over"]:
            raise ValueError("This story has ended. Start a new one.")
        if s["pending_revision"]:
            raise ValueError("The Editor's revision is waiting. Accept it or strike it out.")
        action = (action or "").strip()
        if not action:
            raise ValueError("Type an action or tap a choice.")
        action = action[:400]
        if rewrite and s["ink"] < REWRITE_COST + 1:
            raise ValueError("A Rewrite costs %d Ink, and you can't spend your last drop." % REWRITE_COST)

        msgs = self._narrator_messages(action, rewrite)
        chain = self.chain("narrator")
        data, model = None, ""
        for attempt in range(2):
            text, model = self.client.chat(msgs, chain, max_tokens=1400, temperature=0.95,
                                           on_status=on_status, cancel=cancel)
            data = self._parse_scene(text)
            if data:
                break
            # wrong format: let the next model in the chain try once
            chain = [m for m in chain if m != model]
            if on_status:
                on_status("The Narrator's page smudged... another voice tries")
            if not chain:
                break
        if not data:
            raise ORError("content", "The Narrator's reply was garbled. Try again.")

        # ---- apply (from here on, state changes)
        self.backup()
        events = []
        finale = s["pages"] >= PAGES_TO_WIN
        if action != "__BEGIN__":
            label = ("REWRITE: " if rewrite else "") + action
            s["log"].append({"kind": "player", "text": label})
            s["history"].append({"who": "player", "text": label})
        if rewrite:
            s["ink"] -= REWRITE_COST

        scene = str(data.get("scene", "")).strip()[:3500]
        s["log"].append({"kind": "narration", "text": scene})
        s["history"].append({"who": "narrator", "text": scene})
        s["models_used"]["narrator"] = model

        d_ink = _int(data.get("ink"), -3, 3)
        d_coh = _int(data.get("coherence"), -2, 1)
        d_lore = _int(data.get("lore"), 0, 5)
        s["ink"] = max(0, min(MAX_INK, s["ink"] + d_ink))
        s["coherence"] = max(0, min(MAX_COHERENCE, s["coherence"] + d_coh))
        s["lore"] += d_lore
        changes = []
        if d_ink:
            changes.append("Ink %+d" % d_ink)
        if d_coh:
            changes.append("Coherence %+d" % d_coh)
        if d_lore:
            changes.append("Lore +%d" % d_lore)

        if _truthy(data.get("page_found")) and s["turn"] >= 1 and not finale:
            s["pages"] = min(PAGES_TO_WIN, s["pages"] + 1)
            changes.append("LOST PAGE FOUND (%d/7)" % s["pages"])
            events.append("page")

        for it in _str_list(data.get("lose_items")):
            match = next((x for x in s["inventory"] if x.lower() == it.lower()
                          or it.lower() in x.lower()), None)
            if match:
                s["inventory"].remove(match)
                changes.append("Lost: " + match)
        for it in _str_list(data.get("gain_items")):
            if it.lower() not in [x.lower() for x in s["inventory"]] and len(s["inventory"]) < 12:
                s["inventory"].append(it)
                changes.append("Gained: " + it)
        loc = str(data.get("location", "")).strip()
        if loc:
            s["location"] = loc[:60]
        if changes:
            s["log"].append({"kind": "system", "text": " | ".join(changes)})

        choices = _str_list(data.get("choices"), limit=3, maxlen=90)
        s["turn"] += 1

        # ---- endings
        ending = str(data.get("ending", "") or "").strip()
        if finale:
            s["game_over"] = True
            s["fate"] = "won"
            s["ending"] = ending[:80] or "The Unwritten, Written"
            s["log"].append({"kind": "system", "text": "THE END: " + s["ending"]})
            s["choices"] = []
            self.save()
            return {"events": events + ["ending"], "ended": True}
        if s["pages"] >= PAGES_TO_WIN:
            s["log"].append({"kind": "system",
                             "text": "All seven Lost Pages are yours. The final chapter waits for your next move."})
        if s["ink"] <= 0 or s["coherence"] <= 0:
            fate = "faded" if s["ink"] <= 0 else "unraveled"
            self._end_badly(fate, on_status, cancel)
            self.save()
            return {"events": events + ["ending"], "ended": True}

        s["choices"] = choices if len(choices) >= 2 else GENERIC_CHOICES[:]

        # ---- the Editor strikes? (non-critical)
        if self._editor_due():
            try:
                rev = self._editor_revision(on_status, cancel)
                if rev:
                    s["pending_revision"] = rev
                    s["last_editor_turn"] = s["turn"]
                    events.append("editor")
            except ORError as e:
                if e.kind in ("cancelled",):
                    pass
                # the Editor's silence is not an error for the player
            except Exception:
                pass

        # ---- the Archivist compresses memory (non-critical)
        if (s["turn"] - s["last_compress_turn"] >= COMPRESS_EVERY
                and len(s["history"]) > RECENT_TURNS * 2):
            self._compress(on_status, cancel)

        self.save()
        return {"events": events, "ended": False}

    @staticmethod
    def _parse_scene(text):
        data = extract_json(text)
        if isinstance(data, dict):
            for k in ("scene", "narration", "story", "text", "content"):
                v = data.get(k)
                if isinstance(v, str) and len(v.strip()) >= 40:
                    data["scene"] = v
                    return data
            return None
        # No JSON at all: accept plain prose if it reads like a scene.
        prose = re.sub(r"<think>.*?</think>", "", text or "", flags=re.S).strip()
        if "{" in prose or len(prose) < 80:
            return None
        return {"scene": prose[:2500], "choices": []}

    def _editor_due(self):
        s = self.state
        if s["turn"] < 2 or s["pages"] >= PAGES_TO_WIN:
            return False
        if self.client.usage is not None and self.client.usage.remaining < 3:
            return False
        gap = s["turn"] - s["last_editor_turn"]
        if gap < 3:
            return False
        chance = 0.35 + 0.1 * (gap - 3)
        return self.rng.random() < min(0.8, chance)

    def _recent_text(self, n=6):
        out = []
        for h in self.state["history"][-n:]:
            who = {"player": "PLAYER", "narrator": "NARRATOR", "editor": "EDITOR'S REVISION"}[h["who"]]
            out.append("%s: %s" % (who, h["text"]))
        return "\n".join(out)

    def _editor_revision(self, on_status, cancel):
        s = self.state
        if on_status:
            on_status("Red ink is bleeding into the margin...")
        msgs = [
            {"role": "system", "content": EDITOR_SYSTEM.format(name=s["name"])},
            {"role": "user", "content": self._status_block() + "\n\nWHAT JUST HAPPENED:\n"
             + self._recent_text(4) + "\n\nWrite your margin note and revision. JSON only."},
        ]
        text, model = self.client.chat(msgs, self.chain("editor"), max_tokens=500,
                                       temperature=1.0, on_status=None, cancel=cancel,
                                       max_models=2, max_attempts=2)
        data = extract_json(text)
        if not data or not str(data.get("note", "")).strip():
            return None
        s["models_used"]["editor"] = model
        lose = str(data.get("lose_item", "") or "").strip()
        match = next((x for x in s["inventory"] if lose and (x.lower() == lose.lower()
                      or lose.lower() in x.lower())), None)
        return {
            "note": str(data["note"]).strip()[:600],
            "revision": str(data.get("revision", "")).strip()[:300] or "Something small and important is no longer where you left it.",
            "lose_item": match or "",
            "coherence": _int(data.get("coherence"), -2, 0, -1),
        }

    def resolve_revision(self, accept):
        """Accept: the revision becomes true (coherence cost, +1 lore).
        Strike: spend Ink to cross it out. No API call either way."""
        s = self.state
        rev = s.get("pending_revision")
        if not rev:
            return
        if not accept:
            if s["ink"] < STRIKE_COST + 1:
                raise ValueError("Striking it out costs %d Ink. You don't have enough." % STRIKE_COST)
            s["ink"] -= STRIKE_COST
            s["log"].append({"kind": "system",
                             "text": "You strike the Editor's words through. Ink -%d. The page holds." % STRIKE_COST})
            s["history"].append({"who": "editor",
                                 "text": "(The Editor tried to revise reality, but %s struck it out. Nothing changed, and the Editor is furious.)" % s["name"]})
        else:
            changes = []
            s["coherence"] = max(0, s["coherence"] + rev.get("coherence", -1))
            if rev.get("coherence"):
                changes.append("Coherence %d" % rev["coherence"])
            if rev.get("lose_item") and rev["lose_item"] in s["inventory"]:
                s["inventory"].remove(rev["lose_item"])
                changes.append("Lost: " + rev["lose_item"])
            s["lore"] += 1
            changes.append("Lore +1")
            s["log"].append({"kind": "system", "text": "The revision stands: " + rev["revision"] + "  (" + " | ".join(changes) + ")"})
            s["history"].append({"who": "editor", "text": rev["revision"]})
        s["pending_revision"] = None
        if s["coherence"] <= 0 or s["ink"] <= 0:
            fate = "faded" if s["ink"] <= 0 else "unraveled"
            self._end_badly(fate, None, None)
        self.save()

    def _compress(self, on_status, cancel):
        s = self.state
        keep = RECENT_TURNS * 2
        old = s["history"][:-keep]
        if not old:
            return
        if on_status:
            on_status("The Archivist files away old chapters...")
        text_old = "\n".join("%s: %s" % (h["who"].upper(), h["text"]) for h in old)
        prompt = ("EARLIER MEMORY: " + (s["summary"] or "(none)") +
                  "\n\nNEW EVENTS TO FOLD IN:\n" + text_old[-9000:])
        try:
            text, model = self.client.chat(
                [{"role": "system", "content": ARCHIVIST_SUMMARY},
                 {"role": "user", "content": prompt}],
                self.chain("archivist"), max_tokens=500, temperature=0.4,
                cancel=cancel, max_models=2, max_attempts=2)
            summary = re.sub(r"<think>.*?</think>", "", text, flags=re.S).strip()
            if len(summary) > 40:
                s["summary"] = summary[:1600]
                s["models_used"]["archivist"] = model
                s["history"] = s["history"][-keep:]
                s["last_compress_turn"] = s["turn"]
                return
        except ORError:
            pass
        # fallback: keep a crude rolling memory so prompts never balloon
        crude = " ".join(h["text"][:160] for h in old if h["who"] != "player")
        s["summary"] = (s["summary"] + " " + crude)[-1600:].strip()
        s["history"] = s["history"][-keep:]
        s["last_compress_turn"] = s["turn"]

    def _end_badly(self, fate, on_status, cancel):
        s = self.state
        s["game_over"] = True
        s["fate"] = fate
        s["choices"] = []
        s["pending_revision"] = None
        title = {"faded": "Faded from the Page", "unraveled": "The Story Unravels"}[fate]
        s["ending"] = title
        epilogue = None
        if self.client.usage is None or self.client.usage.remaining >= 2:
            try:
                if on_status:
                    on_status("The Archivist is writing your epilogue...")
                fate_txt = {"faded": "they ran out of Ink and faded from the page",
                            "unraveled": "their story lost all coherence and unravelled"}[fate]
                text, model = self.client.chat(
                    [{"role": "system", "content": ARCHIVIST_EPILOGUE.format(name=s["name"], fate=fate_txt)},
                     {"role": "user", "content": "STORY SO FAR: " + (s["summary"] or "")
                      + "\n\nFINAL MOMENTS:\n" + self._recent_text(6)}],
                    self.chain("archivist"), max_tokens=500, temperature=0.8,
                    cancel=cancel, max_models=2, max_attempts=2)
                epilogue = re.sub(r"<think>.*?</think>", "", text, flags=re.S).strip()
                if len(epilogue) < 40:
                    epilogue = None
            except ORError:
                epilogue = None
        s["log"].append({"kind": "editor" if fate == "faded" else "system",
                         "text": epilogue or STATIC_ENDINGS[fate]})
        s["log"].append({"kind": "system", "text": "THE END: " + title})

    # ----- helpers for the UI
    def score_line(self):
        s = self.state
        return ("%s  |  %d turns  |  %d/7 pages  |  %d lore"
                % (s["ending"] or "Unfinished", s["turn"], s["pages"], s["lore"]))
