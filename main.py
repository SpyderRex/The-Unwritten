"""
THE UNWRITTEN - an AI role-playing game for Android (Kivy + OpenRouter).
"""

import json
import os
import threading
import traceback

from kivy.app import App
from kivy.clock import Clock, mainthread
from kivy.core.window import Window
from kivy.lang import Builder
from kivy.metrics import dp, sp
from kivy.properties import (BooleanProperty, ListProperty, NumericProperty,
                             StringProperty)
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.button import Button
from kivy.uix.label import Label
from kivy.uix.popup import Popup
from kivy.uix.screenmanager import FadeTransition, Screen, ScreenManager
from kivy.utils import escape_markup, platform

from engine import ORIGINS, PAGES_TO_WIN, REWRITE_COST, STRIKE_COST, Engine
from openrouter import (FALLBACK_MODELS, FRIENDLY, OpenRouterClient, ORError,
                        UsageTracker, assign_roles)

__version__ = "1.0.0"

INK = (0.91, 0.86, 0.75, 1)      # parchment text
BG = (0.07, 0.06, 0.07, 1)       # near-black paper
RED = (0.93, 0.33, 0.33, 1)
BLUE = (0.55, 0.75, 1, 1)
DIM = (0.6, 0.57, 0.52, 1)
GOLD = (0.95, 0.78, 0.38, 1)

KV = r"""
#:import dp kivy.metrics.dp
#:import sp kivy.metrics.sp

<WrapLabel@Label>:
    size_hint_y: None
    text_size: self.width, None
    height: self.texture_size[1]
    markup: True
    color: 0.91, 0.86, 0.75, 1
    font_size: sp(16) * app.text_scale

<InkButton@Button>:
    background_normal: ''
    background_down: ''
    background_color: (0.2, 0.17, 0.15, 1) if self.state == 'normal' else (0.35, 0.28, 0.2, 1)
    color: 0.95, 0.9, 0.8, 1
    font_size: sp(16) * app.text_scale
    size_hint_y: None
    height: dp(52)
    disabled_color: 0.5, 0.48, 0.45, 1

<ChoiceButton@Button>:
    background_normal: ''
    background_down: ''
    background_color: (0.13, 0.12, 0.16, 1) if self.state == 'normal' else (0.26, 0.22, 0.3, 1)
    color: 0.82, 0.88, 1, 1
    halign: 'left'
    valign: 'middle'
    markup: True
    text_size: self.width - dp(24), None
    size_hint_y: None
    height: max(dp(48), self.texture_size[1] + dp(18))
    font_size: sp(15) * app.text_scale

<Field@TextInput>:
    background_color: 0.14, 0.13, 0.13, 1
    foreground_color: 0.95, 0.9, 0.8, 1
    cursor_color: 0.95, 0.78, 0.38, 1
    hint_text_color: 0.5, 0.47, 0.43, 1
    font_size: sp(16) * app.text_scale
    padding: dp(10), dp(12)
    write_tab: False

<Header@Label>:
    size_hint_y: None
    height: dp(36)
    color: 0.95, 0.78, 0.38, 1
    bold: True
    font_size: sp(18) * app.text_scale
    text_size: self.size
    halign: 'left'
    valign: 'middle'

<TitleScreen>:
    BoxLayout:
        orientation: 'vertical'
        padding: dp(28)
        spacing: dp(14)
        canvas.before:
            Color:
                rgba: 0.07, 0.06, 0.07, 1
            Rectangle:
                pos: self.pos
                size: self.size
        Widget:
            size_hint_y: 0.6
        Label:
            text: 'THE\nUNWRITTEN'
            halign: 'center'
            font_size: sp(46)
            bold: True
            color: 0.95, 0.78, 0.38, 1
            size_hint_y: None
            height: dp(130)
        Label:
            text: 'You woke up inside an unfinished novel.\nOne author wants you dead. One wants to see what you do.'
            halign: 'center'
            color: 0.75, 0.7, 0.62, 1
            font_size: sp(15) * app.text_scale
            text_size: self.width, None
            size_hint_y: None
            height: self.texture_size[1] + dp(10)
        Widget:
            size_hint_y: 0.3
        InkButton:
            text: 'Continue the story'
            disabled: not root.can_continue
            on_release: app.continue_game()
        InkButton:
            text: 'Begin a new story'
            on_release: app.goto('newgame')
        InkButton:
            text: 'Settings and API key'
            on_release: app.goto('settings')
        InkButton:
            text: 'How to play'
            on_release: app.goto('help')
        Label:
            text: root.status
            markup: True
            color: 0.6, 0.57, 0.52, 1
            font_size: sp(13)
            text_size: self.width, None
            halign: 'center'
            size_hint_y: None
            height: self.texture_size[1] + dp(16)
        Widget:
            size_hint_y: 0.2

<NewGameScreen>:
    BoxLayout:
        orientation: 'vertical'
        padding: dp(18)
        spacing: dp(10)
        canvas.before:
            Color:
                rgba: 0.07, 0.06, 0.07, 1
            Rectangle:
                pos: self.pos
                size: self.size
        Header:
            text: 'Who are you?'
        Field:
            id: name_in
            hint_text: 'Your character\'s name'
            multiline: False
            size_hint_y: None
            height: dp(50)
        Header:
            text: 'Where did you come from?'
        ScrollView:
            do_scroll_x: False
            BoxLayout:
                id: origins
                orientation: 'vertical'
                size_hint_y: None
                height: self.minimum_height
                spacing: dp(8)
        BoxLayout:
            size_hint_y: None
            height: dp(52)
            spacing: dp(10)
            InkButton:
                text: 'Back'
                size_hint_x: 0.35
                on_release: app.goto('title')
            InkButton:
                text: 'Open the book'
                background_color: (0.45, 0.3, 0.12, 1) if self.state == 'normal' else (0.6, 0.4, 0.15, 1)
                on_release: app.start_new_game(name_in.text, root.origin)

<GameScreen>:
    BoxLayout:
        orientation: 'vertical'
        canvas.before:
            Color:
                rgba: 0.07, 0.06, 0.07, 1
            Rectangle:
                pos: self.pos
                size: self.size
        # ---------- stat bar
        BoxLayout:
            size_hint_y: None
            height: dp(50)
            padding: dp(8), dp(4)
            spacing: dp(6)
            canvas.before:
                Color:
                    rgba: 0.12, 0.1, 0.1, 1
                Rectangle:
                    pos: self.pos
                    size: self.size
            Label:
                text: root.stats
                markup: True
                font_size: sp(14) * app.text_scale
                text_size: self.size
                halign: 'left'
                valign: 'middle'
                color: 0.91, 0.86, 0.75, 1
            Button:
                text: 'Journal'
                size_hint_x: None
                width: dp(80)
                background_normal: ''
                background_color: 0.22, 0.18, 0.15, 1
                font_size: sp(14)
                on_release: app.show_journal()
            Button:
                text: 'Menu'
                size_hint_x: None
                width: dp(66)
                background_normal: ''
                background_color: 0.22, 0.18, 0.15, 1
                font_size: sp(14)
                on_release: app.goto('title')
        # ---------- story
        ScrollView:
            id: sv
            do_scroll_x: False
            bar_width: dp(4)
            BoxLayout:
                id: story
                orientation: 'vertical'
                size_hint_y: None
                height: self.minimum_height
                padding: dp(14), dp(12)
                spacing: dp(12)
        # ---------- busy / error line
        Label:
            text: root.busy_text
            markup: True
            size_hint_y: None
            height: (self.texture_size[1] + dp(10)) if self.text else 0
            opacity: 1 if self.text else 0
            text_size: self.width - dp(20), None
            halign: 'center'
            color: 0.95, 0.78, 0.38, 1
            font_size: sp(14) * app.text_scale
        # ---------- action area
        BoxLayout:
            id: actions
            orientation: 'vertical'
            size_hint_y: None
            height: self.minimum_height
            padding: dp(8), dp(4), dp(8), dp(8)
            spacing: dp(6)

<SettingsScreen>:
    BoxLayout:
        orientation: 'vertical'
        canvas.before:
            Color:
                rgba: 0.07, 0.06, 0.07, 1
            Rectangle:
                pos: self.pos
                size: self.size
        ScrollView:
            do_scroll_x: False
            BoxLayout:
                orientation: 'vertical'
                size_hint_y: None
                height: self.minimum_height
                padding: dp(16)
                spacing: dp(10)
                Header:
                    text: 'OpenRouter API key'
                WrapLabel:
                    text: 'Paste your key (it starts with sk-or-). It is stored only on this phone, in the app\'s private storage.'
                    color: 0.6, 0.57, 0.52, 1
                    font_size: sp(13) * app.text_scale
                BoxLayout:
                    size_hint_y: None
                    height: dp(50)
                    spacing: dp(6)
                    Field:
                        id: key_in
                        multiline: False
                        password: not show_key.active
                        hint_text: 'sk-or-v1-...'
                    BoxLayout:
                        size_hint_x: None
                        width: dp(70)
                        orientation: 'vertical'
                        CheckBox:
                            id: show_key
                        Label:
                            text: 'show'
                            font_size: sp(12)
                            color: 0.6, 0.57, 0.52, 1
                BoxLayout:
                    size_hint_y: None
                    height: dp(52)
                    spacing: dp(8)
                    InkButton:
                        text: 'Save key'
                        on_release: app.save_key(key_in.text)
                    InkButton:
                        text: 'Test key'
                        on_release: app.test_key(key_in.text)
                WrapLabel:
                    text: root.key_status
                    font_size: sp(14) * app.text_scale

                Header:
                    text: 'Daily call limit'
                WrapLabel:
                    text: root.usage_text
                    color: 0.6, 0.57, 0.52, 1
                    font_size: sp(13) * app.text_scale
                BoxLayout:
                    size_hint_y: None
                    height: dp(50)
                    spacing: dp(8)
                    Field:
                        id: limit_in
                        multiline: False
                        input_filter: 'int'
                        hint_text: '1000'
                    InkButton:
                        text: 'Set limit'
                        size_hint_x: 0.5
                        on_release: app.save_limit(limit_in.text)

                Header:
                    text: 'The three voices (free models)'
                WrapLabel:
                    text: root.models_status
                    color: 0.6, 0.57, 0.52, 1
                    font_size: sp(13) * app.text_scale
                InkButton:
                    text: 'Refresh free models from OpenRouter'
                    on_release: app.refresh_models()
                WrapLabel:
                    text: 'Narrator (writes the world)'
                Spinner:
                    id: sp_narrator
                    size_hint_y: None
                    height: dp(46)
                    font_size: sp(13)
                    text: app.roles.get('narrator', '') or '(none)'
                    values: app.model_list
                    on_text: app.set_role('narrator', self.text)
                WrapLabel:
                    text: 'Editor (the rival who revises you)'
                Spinner:
                    id: sp_editor
                    size_hint_y: None
                    height: dp(46)
                    font_size: sp(13)
                    text: app.roles.get('editor', '') or '(none)'
                    values: app.model_list
                    on_text: app.set_role('editor', self.text)
                WrapLabel:
                    text: 'Archivist (memory and epilogues)'
                Spinner:
                    id: sp_archivist
                    size_hint_y: None
                    height: dp(46)
                    font_size: sp(13)
                    text: app.roles.get('archivist', '') or '(none)'
                    values: app.model_list
                    on_text: app.set_role('archivist', self.text)

                Header:
                    text: 'Text size'
                Slider:
                    size_hint_y: None
                    height: dp(40)
                    min: 0.8
                    max: 1.5
                    step: 0.05
                    value: app.text_scale
                    on_value: app.set_text_scale(self.value)
                Widget:
                    size_hint_y: None
                    height: dp(10)
        InkButton:
            text: 'Back'
            on_release: app.go_back()

<HelpScreen>:
    BoxLayout:
        orientation: 'vertical'
        canvas.before:
            Color:
                rgba: 0.07, 0.06, 0.07, 1
            Rectangle:
                pos: self.pos
                size: self.size
        ScrollView:
            do_scroll_x: False
            BoxLayout:
                orientation: 'vertical'
                size_hint_y: None
                height: self.minimum_height
                padding: dp(18)
                spacing: dp(12)
                WrapLabel:
                    text: app.help_text
        InkButton:
            text: 'Back'
            on_release: app.go_back()
"""

HELP = """[b][color=f2c760]THE UNWRITTEN[/color][/b]

You are a character who has realised you live inside an unfinished novel. Three AI voices, each played by a different free model, share the book with you:

[b]The Narrator[/b] writes the world around you and reacts to everything you do.

[color=ee5555][b]The Editor[/b][/color] believes you are a mistake and writes cruel revisions in the margins. When a revision appears you can [b]accept[/b] it (lose Coherence, learn something: +1 Lore) or [b]strike it out[/b] for %d Ink.

[b]The Archivist[/b] keeps the story's memory, so the authors never lose the thread, and writes your epilogue if you fall.

[b][color=f2c760]Your goal[/color][/b]
Find the [b]seven Lost Pages[/b] of the original manuscript. With all seven, the final chapter lets you write your own ending. Pages are never free: solve riddles, make bargains, take risks.

[b][color=f2c760]Your stats[/color][/b]
[b]Ink[/b] is your life and your power. At 0 you fade from the page.
[b]Coherence[/b] is your sanity and the story's stability. At 0 the story unravels.
[b]Lore[/b] is your score: secrets uncovered.

[b][color=f2c760]How to act[/color][/b]
Tap one of the three suggested actions, or type anything you like. Turn on [b]Rewrite[/b] before sending to spend %d Ink and edit reality itself ("The locked door was never locked"). The Narrator must honour it, though rewrites have a way of being ironic.

[b][color=f2c760]Calls and limits[/color][/b]
Each turn usually uses 1 call, sometimes 2 or 3 (when the Editor strikes or the Archivist files memories). The counter on the title screen tracks your daily calls and resets at midnight UTC (6 pm Central). If a model fails, the next voice takes over automatically; if everything fails, tap [b]Try again[/b] and nothing is lost. The game saves after every turn.
""" % (STRIKE_COST, REWRITE_COST)


class TitleScreen(Screen):
    can_continue = BooleanProperty(False)
    status = StringProperty("")


class NewGameScreen(Screen):
    origin = StringProperty("margin")

    def on_kv_post(self, *a):
        box = self.ids.origins
        self._btns = {}
        for key, o in ORIGINS.items():
            b = Button(markup=True, background_normal="", halign="left", valign="middle",
                       size_hint_y=None, font_size=sp(15))
            b.text = "[b]%s[/b]\n%s" % (o["title"], escape_markup(o["blurb"]))
            b.bind(width=lambda w, v: setattr(w, "text_size", (v - dp(24), None)))
            b.bind(texture_size=lambda w, v: setattr(w, "height", max(dp(70), v[1] + dp(22))))
            b.bind(on_release=lambda w, k=key: self.pick(k))
            self._btns[key] = b
            box.add_widget(b)
        self.pick("margin")

    def pick(self, key):
        self.origin = key
        for k, b in self._btns.items():
            b.background_color = (0.4, 0.28, 0.12, 1) if k == key else (0.15, 0.13, 0.12, 1)
            b.color = (1, 0.95, 0.85, 1) if k == key else (0.75, 0.7, 0.62, 1)


class GameScreen(Screen):
    stats = StringProperty("")
    busy_text = StringProperty("")


class SettingsScreen(Screen):
    key_status = StringProperty("")
    usage_text = StringProperty("")
    models_status = StringProperty("")


class HelpScreen(Screen):
    pass


def make_entry(kind, text, scale):
    t = escape_markup(text)
    if kind == "player":
        t = "[i][color=8cc0ff]> %s[/color][/i]" % t
        size = sp(15) * scale
    elif kind == "editor":
        t = "[color=ee5555][i]%s[/i][/color]" % t
        size = sp(16) * scale
    elif kind == "system":
        t = "[color=9a9285][size=%d]%s[/size][/color]" % (int(sp(13) * scale), t)
        size = sp(13) * scale
    elif kind == "error":
        t = "[color=ffb347]%s[/color]" % t
        size = sp(14) * scale
    else:
        size = sp(16) * scale
    lbl = Label(text=t, markup=True, size_hint_y=None, color=INK, font_size=size,
                halign="left", valign="top", line_height=1.15)
    lbl.bind(width=lambda w, v: setattr(w, "text_size", (v, None)))
    lbl.bind(texture_size=lambda w, v: setattr(w, "height", v[1]))
    return lbl


class UnwrittenApp(App):
    text_scale = NumericProperty(1.0)
    model_list = ListProperty([])
    roles = {}
    help_text = StringProperty(HELP)
    busy = BooleanProperty(False)

    # ------------------------------------------------------------ setup
    def build(self):
        self.title = "The Unwritten"
        Window.clearcolor = BG
        if platform == "android":
            Window.softinput_mode = "below_target"
        Window.bind(on_keyboard=self._on_key)

        d = self.user_data_dir
        self.settings_path = os.path.join(d, "settings.json")
        self.cfg = self._load_cfg()
        self.text_scale = float(self.cfg.get("text_scale", 1.0))
        self.usage = UsageTracker(os.path.join(d, "usage.json"),
                                  int(self.cfg.get("daily_limit", 1000)))
        self.client = OpenRouterClient(self.cfg.get("api_key", ""), self.usage)
        models = self.cfg.get("models") or list(FALLBACK_MODELS)
        self.model_list = models
        self.roles = self.cfg.get("roles") or assign_roles(models)
        self.engine = Engine(self.client, os.path.join(d, "save.json"), self.roles)
        self.engine.all_models = models
        self.cancel = threading.Event()
        self.last_request = None        # what to re-run on "Try again"
        self.error_text = ""
        self.history_stack = []

        Builder.load_string(KV)
        self.sm = ScreenManager(transition=FadeTransition(duration=0.18))
        self.sm.add_widget(TitleScreen(name="title"))
        self.sm.add_widget(NewGameScreen(name="newgame"))
        self.sm.add_widget(GameScreen(name="game"))
        self.sm.add_widget(SettingsScreen(name="settings"))
        self.sm.add_widget(HelpScreen(name="help"))
        self.refresh_title()

        if not self.cfg.get("api_key"):
            Clock.schedule_once(lambda dt: self.goto("settings"), 0.3)
        # refresh the free-model list once a day in the background
        import time
        if time.time() - float(self.cfg.get("models_time", 0)) > 86400:
            Clock.schedule_once(lambda dt: self.refresh_models(silent=True), 1.0)
        return self.sm

    def _load_cfg(self):
        try:
            with open(self.settings_path, "r", encoding="utf-8") as f:
                c = json.load(f)
                return c if isinstance(c, dict) else {}
        except Exception:
            return {}

    def save_cfg(self):
        try:
            tmp = self.settings_path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(self.cfg, f)
            os.replace(tmp, self.settings_path)
        except Exception:
            traceback.print_exc()

    # ------------------------------------------------------------ navigation
    def goto(self, name):
        cur = self.sm.current
        if cur != name:
            self.history_stack.append(cur)
        if name == "title":
            self.refresh_title()
        if name == "settings":
            self.refresh_settings()
        self.sm.current = name

    def go_back(self):
        prev = self.history_stack.pop() if self.history_stack else "title"
        if prev == "game" and not self.engine.state:
            prev = "title"
        if prev == "title":
            self.refresh_title()
        self.sm.current = prev

    def _on_key(self, window, key, *args):
        if key == 27:              # Android back button
            if self.sm.current == "title":
                return False       # let Android close the app
            if self.sm.current == "game":
                self.goto("title")
            else:
                self.go_back()
            return True
        return False

    def on_pause(self):
        try:
            if self.engine.state:
                self.engine.save()
        except Exception:
            pass
        return True

    def on_resume(self):
        self.refresh_title()

    def on_stop(self):
        self.cancel.set()
        try:
            if self.engine.state:
                self.engine.save()
        except Exception:
            pass

    # ------------------------------------------------------------ title
    def refresh_title(self):
        t = self.sm.get_screen("title") if hasattr(self, "sm") else None
        if not t:
            return
        has = self.engine.state is not None and not self.engine.state.get("game_over")
        if not has and self.engine.has_save():
            try:
                with open(self.engine.save_path, "r", encoding="utf-8") as f:
                    has = not json.load(f).get("game_over", False)
            except Exception:
                has = False
        t.can_continue = bool(has)
        key = "set" if self.cfg.get("api_key") else "[color=ee5555]not set[/color]"
        t.status = ("API key: %s   |   calls today: %d / %d   |   v%s"
                    % (key, self.usage.used, self.usage.limit, __version__))

    # ------------------------------------------------------------ settings
    def refresh_settings(self):
        s = self.sm.get_screen("settings")
        k = self.cfg.get("api_key", "")
        s.ids.key_in.text = k
        s.key_status = ("Key saved (ends ...%s)." % k[-4:]) if k else "[color=ee5555]No key saved yet.[/color]"
        s.ids.limit_in.text = str(self.usage.limit)
        s.usage_text = ("Used today: %d of %d. The counter resets at midnight UTC (6 pm Central). "
                        "Keep this at or below your OpenRouter allowance." % (self.usage.used, self.usage.limit))
        n = len(self.model_list)
        s.models_status = ("%d free models available. Each voice falls back on the others if its model fails. "
                           "Gemma and Nemotron models are skipped." % n)

    def save_key(self, key):
        key = (key or "").strip().replace("\n", "").replace(" ", "")
        s = self.sm.get_screen("settings")
        if key and not key.startswith("sk-"):
            s.key_status = "[color=ee5555]That doesn't look like an OpenRouter key (they start with sk-or-).[/color]"
            return
        self.cfg["api_key"] = key
        self.save_cfg()
        self.client.api_key = key
        s.key_status = ("Key saved (ends ...%s). Tap Test key to check it." % key[-4:]) if key else "Key removed."

    def test_key(self, key):
        self.save_key(key)
        s = self.sm.get_screen("settings")
        if not self.client.api_key:
            return
        s.key_status = "Checking with OpenRouter..."

        def work():
            return self.client.check_key()

        def ok(info):
            limit = info.get("limit")
            rem = info.get("limit_remaining")
            free = info.get("is_free_tier")
            parts = ["[color=7ddc7d]Key works.[/color]"]
            if info.get("label"):
                parts.append("Label: %s." % escape_markup(str(info["label"])))
            if free is not None:
                parts.append("Free tier: %s." % ("yes" if free else "no (credits purchased)"))
            if limit is not None:
                parts.append("Credit limit: %s, remaining: %s." % (limit, rem))
            s.key_status = " ".join(parts)

        def err(e):
            s.key_status = "[color=ee5555]%s[/color]" % escape_markup(getattr(e, "message", str(e)))

        self.run_async(work, ok, err)

    def save_limit(self, text):
        try:
            n = max(1, min(100000, int(text)))
        except Exception:
            return
        self.cfg["daily_limit"] = n
        self.usage.limit = n
        self.save_cfg()
        self.refresh_settings()

    def refresh_models(self, silent=False):
        s = self.sm.get_screen("settings")
        if not silent:
            s.models_status = "Asking OpenRouter for the current free models..."

        def ok(models):
            import time
            if not models:
                if not silent:
                    s.models_status = "[color=ee5555]OpenRouter returned no free models. Keeping the current list.[/color]"
                return
            self.cfg["models"] = models
            self.cfg["models_time"] = time.time()
            self.model_list = models
            self.engine.all_models = models
            # keep chosen roles if still available, otherwise reassign
            fresh = assign_roles(models)
            for r in ("narrator", "editor", "archivist"):
                if self.roles.get(r) not in models:
                    self.roles[r] = fresh[r]
            self.cfg["roles"] = self.roles
            self.engine.roles = self.roles
            self.save_cfg()
            self.refresh_settings()
            for r in ("narrator", "editor", "archivist"):
                s.ids["sp_" + r].text = self.roles[r]

        def err(e):
            if not silent:
                s.models_status = "[color=ee5555]%s[/color]" % escape_markup(getattr(e, "message", str(e)))

        self.run_async(self.client.list_free_models, ok, err)

    def set_role(self, role, model):
        if not model or model == "(none)":
            return
        self.roles[role] = model
        self.cfg["roles"] = self.roles
        self.engine.roles = self.roles
        self.save_cfg()

    def set_text_scale(self, v):
        self.text_scale = round(float(v), 2)
        self.cfg["text_scale"] = self.text_scale
        self.save_cfg()
        if self.engine.state and hasattr(self, "sm"):
            Clock.unschedule(self._rebuild_later)
            Clock.schedule_once(self._rebuild_later, 0.4)

    def _rebuild_later(self, dt):
        self.render_story(full=True)

    # ------------------------------------------------------------ threading
    def run_async(self, work, on_ok, on_err):
        def runner():
            try:
                res = work()
            except Exception as e:     # noqa
                if not isinstance(e, (ORError, ValueError)):
                    traceback.print_exc()
                    e = ORError("unknown", FRIENDLY["unknown"], repr(e))
                self._post(on_err, e)
                return
            self._post(on_ok, res)
        threading.Thread(target=runner, daemon=True).start()

    @mainthread
    def _post(self, fn, arg):
        try:
            fn(arg)
        except Exception:
            traceback.print_exc()

    # ------------------------------------------------------------ game flow
    def continue_game(self):
        if self.engine.state is None or self.engine.state.get("game_over"):
            if not self.engine.load():
                self.popup("No saved story", "The save file couldn't be read. Start a new story.")
                return
        self.error_text = ""
        self.goto("game")
        self.render_story(full=True)

    def start_new_game(self, name, origin):
        if not self.cfg.get("api_key"):
            self.popup("API key needed", "Add your OpenRouter API key in Settings first.")
            return
        if self.engine.has_save() and self.engine.state and not self.engine.state.get("game_over"):
            self.confirm("Start over?", "Your current story will be lost.",
                         lambda: self._really_new(name, origin))
            return
        if self.engine.has_save() and self.engine.state is None:
            self.confirm("Start over?", "Your saved story will be replaced.",
                         lambda: self._really_new(name, origin))
            return
        self._really_new(name, origin)

    def _really_new(self, name, origin):
        self.engine.delete_save()
        self.engine.state = None
        self.history_stack = ["title"]
        self.sm.current = "game"
        self.sm.get_screen("game").ids.story.clear_widgets()
        self.last_request = ("new", name, origin)
        self._run_turn(lambda st, c: self.engine.new_game(name, origin, st, c))

    def send_action(self, text, rewrite=False):
        text = (text or "").strip()
        if self.busy or not text:
            return
        self.last_request = ("turn", text, rewrite)
        self._run_turn(lambda st, c: self.engine.take_turn(text, rewrite, st, c))

    def retry(self):
        req = self.last_request
        if not req or self.busy:
            return
        if req[0] == "new":
            if self.engine.state and self.engine.state["turn"] == 0:
                self._run_turn(lambda st, c: self.engine.take_turn("__BEGIN__", False, st, c))
            else:
                self._really_new(req[1], req[2])
        else:
            self.send_action(req[1], req[2])

    def _run_turn(self, fn):
        self.busy = True
        self.error_text = ""
        self.cancel.clear()
        g = self.sm.get_screen("game")
        g.busy_text = "The Narrator is writing..."
        self._dots = 0
        Clock.schedule_interval(self._tick, 0.5)
        self.render_actions()

        def status(msg):
            self._set_busy(msg)

        def ok(res):
            self._end_busy()
            self.last_request = None
            self.render_story()
            ev = res.get("events", []) if isinstance(res, dict) else []
            if "page" in ev:
                self.toast("A Lost Page! (%d/7)" % self.engine.state["pages"])

        def err(e):
            self._end_busy()
            if isinstance(e, ValueError):
                self.error_text = str(e)
                self.last_request = None
            else:
                msg = e.message
                if e.kind == "auth":
                    msg += " (Menu > Settings)"
                self.error_text = msg
                if e.kind in ("cancelled",):
                    self.error_text = ""
            self.render_story()

        self.run_async(lambda: fn(status, self.cancel), ok, err)

    @mainthread
    def _set_busy(self, msg):
        if self.busy:
            self._busy_base = msg

    def _tick(self, dt):
        if not self.busy:
            return False
        self._dots = (self._dots + 1) % 4
        base = getattr(self, "_busy_base", None) or "The Narrator is writing"
        base = base.rstrip(".")
        self.sm.get_screen("game").busy_text = base + "." * self._dots

    def _end_busy(self):
        self.busy = False
        self._busy_base = None
        Clock.unschedule(self._tick)
        self.sm.get_screen("game").busy_text = ""

    def cancel_turn(self):
        self.cancel.set()

    # ------------------------------------------------------------ rendering
    def render_story(self, full=False):
        g = self.sm.get_screen("game")
        box = g.ids.story
        s = self.engine.state
        if s is None:
            box.clear_widgets()
            self.render_actions()
            return
        log = s["log"][-80:]
        shown = getattr(self, "_shown", 0)
        if full or shown > len(s["log"]) or not box.children:
            box.clear_widgets()
            start = max(0, len(s["log"]) - 80)
        else:
            start = shown
        first_new = None
        for e in s["log"][start:]:
            w = make_entry(e["kind"], e["text"], self.text_scale)
            box.add_widget(w)
            if first_new is None and e["kind"] in ("narration", "player"):
                first_new = w
        # trim old widgets on long sessions
        while len(box.children) > 90:
            box.remove_widget(box.children[-1])
        self._shown = len(s["log"])
        self.update_stats()
        self.render_actions()
        target = first_new
        if full or target is None:
            Clock.schedule_once(lambda dt: setattr(g.ids.sv, "scroll_y", 0), 0.15)
        else:
            Clock.schedule_once(lambda dt: g.ids.sv.scroll_to(target, padding=dp(8), animate=True), 0.15)

    def update_stats(self):
        s = self.engine.state
        g = self.sm.get_screen("game")
        if not s:
            g.stats = ""
            return
        ink_c = "ee5555" if s["ink"] <= 4 else "e8dcc0"
        coh_c = "ee5555" if s["coherence"] <= 3 else "e8dcc0"
        g.stats = ("[color=%s]INK [b]%d[/b][/color]   [color=%s]COH [b]%d[/b][/color]   "
                   "[color=f2c760]PAGES [b]%d/%d[/b][/color]   LORE %d"
                   % (ink_c, s["ink"], coh_c, s["coherence"], s["pages"], PAGES_TO_WIN, s["lore"]))

    def render_actions(self):
        g = self.sm.get_screen("game")
        box = g.ids.actions
        box.clear_widgets()
        s = self.engine.state
        from kivy.factory import Factory

        if self.busy:
            b = Factory.InkButton(text="Cancel")
            b.bind(on_release=lambda *_: self.cancel_turn())
            box.add_widget(b)
            return

        if self.error_text:
            box.add_widget(make_entry("error", self.error_text, self.text_scale))
            row = BoxLayout(size_hint_y=None, height=dp(52), spacing=dp(8))
            if self.last_request:
                b = Factory.InkButton(text="Try again")
                b.bind(on_release=lambda *_: self.retry())
                row.add_widget(b)
            if "Settings" in self.error_text or "key" in self.error_text.lower():
                b2 = Factory.InkButton(text="Settings")
                b2.bind(on_release=lambda *_: self.goto("settings"))
                row.add_widget(b2)
            if not self.last_request:
                b3 = Factory.InkButton(text="OK")
                b3.bind(on_release=lambda *_: self._clear_error())
                row.add_widget(b3)
            box.add_widget(row)
            if self.last_request or s is None:
                return

        if s is None:
            return

        if s.get("game_over"):
            box.add_widget(make_entry("system", self.engine.score_line(), self.text_scale))
            b = Factory.InkButton(text="Begin a new story")
            b.bind(on_release=lambda *_: self._after_end())
            box.add_widget(b)
            return

        rev = s.get("pending_revision")
        if rev:
            card = BoxLayout(orientation="vertical", size_hint_y=None, padding=dp(10), spacing=dp(6))
            card.bind(minimum_height=card.setter("height"))
            from kivy.graphics import Color, Rectangle
            with card.canvas.before:
                Color(0.25, 0.06, 0.06, 1)
                rect = Rectangle(pos=card.pos, size=card.size)
            card.bind(pos=lambda w, v: setattr(rect, "pos", v), size=lambda w, v: setattr(rect, "size", v))
            card.add_widget(make_entry("system", "THE EDITOR WRITES IN THE MARGIN:", self.text_scale))
            card.add_widget(make_entry("editor", rev["note"], self.text_scale))
            card.add_widget(make_entry("player", "Revision: " + rev["revision"], self.text_scale))
            box.add_widget(card)
            row = BoxLayout(size_hint_y=None, height=dp(52), spacing=dp(8))
            a = Factory.InkButton(text="Accept it (+1 Lore)")
            a.bind(on_release=lambda *_: self._resolve(True))
            st = Factory.InkButton(text="Strike it out (-%d Ink)" % STRIKE_COST)
            st.disabled = s["ink"] < STRIKE_COST + 1
            st.bind(on_release=lambda *_: self._resolve(False))
            row.add_widget(a)
            row.add_widget(st)
            box.add_widget(row)
            return

        for c in s.get("choices", [])[:3]:
            b = Factory.ChoiceButton(text=escape_markup(c))
            b.bind(on_release=lambda w, c=c: self.send_action(c, False))
            box.add_widget(b)

        row = BoxLayout(size_hint_y=None, height=dp(50), spacing=dp(6))
        ti = Factory.Field(hint_text="Or write your own action...", multiline=False)
        rw = Factory.ToggleButton(text="Rewrite\n-%d Ink" % REWRITE_COST, size_hint_x=None, width=dp(78),
                                  background_normal="", halign="center", font_size=sp(12),
                                  background_color=(0.2, 0.17, 0.15, 1))
        rw.bind(state=lambda w, v: setattr(w, "background_color",
                                           (0.55, 0.15, 0.15, 1) if v == "down" else (0.2, 0.17, 0.15, 1)))
        rw.bind(state=lambda w, v: setattr(ti, "hint_text",
                                           "Edit reality: 'The guard was always asleep'..." if v == "down"
                                           else "Or write your own action..."))
        rw.disabled = s["ink"] < REWRITE_COST + 1
        send = Factory.InkButton(text="Send", size_hint_x=None, width=dp(72), height=dp(50))

        def do_send(*_):
            self.send_action(ti.text, rw.state == "down")

        send.bind(on_release=do_send)
        ti.bind(on_text_validate=do_send)
        row.add_widget(ti)
        row.add_widget(rw)
        row.add_widget(send)
        box.add_widget(row)

    def _clear_error(self):
        self.error_text = ""
        self.render_actions()

    def _resolve(self, accept):
        try:
            self.engine.resolve_revision(accept)
        except ValueError as e:
            self.error_text = str(e)
        self.render_story()

    def _after_end(self):
        self.engine.delete_save()
        self.engine.state = None
        self.goto("newgame")

    # ------------------------------------------------------------ dialogs
    def show_journal(self):
        s = self.engine.state
        if not s:
            return
        inv = "\n".join("  - " + escape_markup(i) for i in s["inventory"]) or "  (nothing)"
        mu = s.get("models_used", {})
        voices = "\n".join("  %s: %s" % (k.title(), escape_markup(v)) for k, v in mu.items()) or "  (none yet)"
        txt = ("[b][color=f2c760]%s[/color][/b], %s\n\n[b]Location:[/b] %s\n[b]Turn:[/b] %d\n"
               "[b]Lost Pages:[/b] %d/7\n\n[b]Carrying:[/b]\n%s\n\n[b]The story so far:[/b]\n%s\n\n"
               "[b]Voices last heard:[/b]\n%s\n\n[b]Calls today:[/b] %d / %d"
               % (escape_markup(s["name"]), ORIGINS[s["origin"]]["title"],
                  escape_markup(s["location"] or "unknown"), s["turn"], s["pages"], inv,
                  escape_markup(s["summary"] or "The Archivist hasn't filed anything yet."),
                  voices, self.usage.used, self.usage.limit))
        self.popup("Journal", txt, markup_ready=True)

    def popup(self, title, text, markup_ready=False):
        from kivy.uix.scrollview import ScrollView
        content = BoxLayout(orientation="vertical", spacing=dp(8), padding=dp(6))
        sv = ScrollView(do_scroll_x=False)
        lbl = Label(text=text if markup_ready else escape_markup(text), markup=True,
                    size_hint_y=None, color=INK, font_size=sp(15) * self.text_scale,
                    halign="left", valign="top")
        lbl.bind(width=lambda w, v: setattr(w, "text_size", (v, None)))
        lbl.bind(texture_size=lambda w, v: setattr(w, "height", v[1]))
        sv.add_widget(lbl)
        content.add_widget(sv)
        btn = Button(text="Close", size_hint_y=None, height=dp(48), background_normal="",
                     background_color=(0.22, 0.18, 0.15, 1))
        content.add_widget(btn)
        p = Popup(title=title, content=content, size_hint=(0.92, 0.8),
                  separator_color=GOLD, title_color=GOLD, background="",
                  background_color=(0.1, 0.09, 0.09, 1))
        btn.bind(on_release=p.dismiss)
        p.open()

    def confirm(self, title, text, on_yes):
        content = BoxLayout(orientation="vertical", spacing=dp(10), padding=dp(8))
        lbl = Label(text=text, color=INK, font_size=sp(15))
        lbl.bind(size=lambda w, v: setattr(w, "text_size", (v[0], None)))
        content.add_widget(lbl)
        row = BoxLayout(size_hint_y=None, height=dp(48), spacing=dp(8))
        no = Button(text="Cancel", background_normal="", background_color=(0.22, 0.18, 0.15, 1))
        yes = Button(text="Yes", background_normal="", background_color=(0.5, 0.15, 0.15, 1))
        row.add_widget(no)
        row.add_widget(yes)
        content.add_widget(row)
        p = Popup(title=title, content=content, size_hint=(0.85, 0.35), title_color=GOLD,
                  separator_color=GOLD, background="", background_color=(0.1, 0.09, 0.09, 1))
        no.bind(on_release=p.dismiss)
        yes.bind(on_release=lambda *_: (p.dismiss(), on_yes()))
        p.open()

    def toast(self, text):
        g = self.sm.get_screen("game")
        g.busy_text = "[b]%s[/b]" % escape_markup(text)
        Clock.schedule_once(lambda dt: setattr(g, "busy_text", "") if not self.busy else None, 3)


if __name__ == "__main__":
    UnwrittenApp().run()
