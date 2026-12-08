# {{appNameText}}

JSON 文件传输 / JSON transfer · `{{packageNameText}}`

Run `main.lua` in NeLuaJ+, or package and install the APK with the matching runtime. Android 8.0/API 26 and up; theme: `{{themeNameText}}`.

- **Open JSON** uses the system file picker. **Load sample** reads `res/raw/sample.json`. **Export copy** opens the system save picker for a new file and writes the full validated content, byte for byte.
- `main.lua` handles picker results, status, and controls. `app/document_io.lua` owns streams and the 256 KiB read limit. `app/json_preview.lua` checks JSON syntax (up to 64 nesting levels) and prepares a short excerpt. The layout and translations live in `res/layout/` and `res/string/`; `app/screen.lua` provides the shared toolbar.
- `saf.pickDocument(mimeType, callback)` and `saf.createDocument(fileName, mimeType, callback)` return a `content` URI to the callback, or `nil` on cancellation. The app uses the URI directly through `ContentResolver`, runs I/O and validation with `xTask(..., ..., "io")`, and closes streams on success and failure. No Internet or storage permission is required.

取消选择、文件无效或读取失败时，保留上一次有效预览。导出取消后还可以重试；写入失败可能留下不完整的新文件。

Try the sample, import valid UTF-8 JSON, export and reopen the copy, then try malformed or oversized JSON and Back from each picker. A cancelled or failed open should leave the previous valid preview available.
