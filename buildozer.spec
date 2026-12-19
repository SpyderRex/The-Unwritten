[app]
title = The Unwritten
package.name = unwritten
package.domain = com.spyderrex
source.dir = .
source.include_exts = py,png,jpg,kv,json,ttf,pem
source.exclude_dirs = .github, bin, .buildozer, tests
version = 1.0.0

# HTTPS uses urllib + the bundled certifi folder (no pip installs needed)
requirements = python3,kivy==2.3.0,openssl

icon.filename = %(source.dir)s/icon.png
presplash.filename = %(source.dir)s/presplash.png
android.presplash_color = #120F11
orientation = portrait
fullscreen = 0

android.permissions = INTERNET, ACCESS_NETWORK_STATE
android.api = 34
android.minapi = 24
android.archs = arm64-v8a, armeabi-v7a
android.accept_sdk_license = True
android.allow_backup = True
android.enable_androidx = True

# Pinned to a stable python-for-android release (newest one is broken)
p4a.branch = v2024.01.21

[buildozer]
log_level = 2
warn_on_root = 1
