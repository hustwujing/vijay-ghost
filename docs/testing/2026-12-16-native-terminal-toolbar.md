# Native terminal toolbar — 0.2.5

The mobile terminal previously displayed both Termux's original extra-key rows and a second custom button row. The custom buttons inherited an unsuitable light background and the footer's four actions were squeezed beside the long keyboard label.

The custom row and footer action buttons have been removed. Termux's native ExtraKeysView owns rendering, Ctrl/Alt state and keyboard toggling. Default order is one row: ESC, CTRL, ALT, LEFT, DOWN, UP, RIGHT, KEYBOARD, TAB. The user explicitly requested Tab at the far right and keyboard immediately to its left. The footer is a compact reverse-channel status strip only. Session switching remains in the native drawer; common commands and terminal settings are in the drawer and long-press menu.

Existing `extra-keys` in `~/.termux/termux.properties` is respected, including multiline/object layouts. Settings changes write only that property atomically, preserving unrelated settings/comments. Font-only updates do not rewrite native key configuration. Advanced terminal retains the native toolbar behavior.

Tests cover native key order/keyboard availability, absence of duplicated footer actions, configuration preservation and settings update boundaries. Final app suite: 199 passing tests; release lint/build, embedded-runtime and APK signature verification passed. Signed 0.2.5 (version code 11) was installed on Huawei and the user confirmed the terminal layout was correct. The Release artifact is provided on the Desktop with the existing signing identity.
