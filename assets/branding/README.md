# vijay ghost artwork

`vijay-ghost-source.png` is the illustration supplied by the user. The character is not redrawn.

- `vijay-ghost-vision.png`: initial local macOS Vision extraction, retained as a reproducible mask source.
- `vijay-ghost-cutout.png`: refined transparent full-resolution character.
- `vijay-ghost-icon.png`: 1024×1024 transparent icon.
- `vijay-ghost-preview.png`: checkerboard QA preview, not used by the app.

`scripts/make-vijay-ghost-icon.swift` regenerates the initial mask locally on macOS 14+. `scripts/make-vijay-ghost-icon.py` (Pillow/OpenCV) restores enclosed pale skin, removes the paper gap inside the ribbon, retains the visible foot at the source canvas edge, and exports the final PNGs and Android density resources. The launcher uses a transparent bitmap wrapper on API 26+ too: a transparent adaptive-icon background rendered as an unwanted black circle during device QA. Foreground/monochrome images are retained as optional future adaptive assets.
