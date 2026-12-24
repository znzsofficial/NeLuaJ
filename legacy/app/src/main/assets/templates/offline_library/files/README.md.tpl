# {{appNameText}}

离线收藏 / Offline collection · `{{packageNameText}}`

在 NeLuaJ+ 打开根目录运行 `main.lua`，也可以打包成 APK 安装运行。Open the project in NeLuaJ+, run `main.lua`, or package and install the APK. No network or storage permission is required.

## 修改入口 / Where to edit

- `res/layout/main.lua`, `res/layout/record_row.lua`：编辑区、搜索和列表行 / Editor, search and record rows.
- `res/string/init.lua`, `res/string/zh.lua`：英语默认文案和中文翻译 / English fallback and Chinese copy.
- `main.lua`：输入校验、按钮事件和任务顺序 / Validation, actions and background task ordering.
- `app/repository.lua`：查询、写入和迁移 / SQLite queries, writes and migrations. Keep database work inside `xTask` with `dispatcher = "io"`.

## 数据库 / Database

SQLite uses the app-private `{{packageNameText}}.offline_library.db`. The generated package name separates projects with different package names when run inside the IDE. The installed APK has its own app data.

Version 1 stores each record’s `id`, `title` and `notes`. Version 2 adds `category TEXT NOT NULL DEFAULT ''`; existing records retain their IDs, titles and notes, with an empty category. New databases start at v2. Creation and upgrade write the schema and its version in one transaction. A newer database version is left unchanged.

## 试一试 / Try it

Add a record with a title, category and multiline notes. Search for part of any of the three fields, including literal `%`, `_` or a quote. Edit the result, save, then close and reopen the app to check that the change persists. To check the upgrade in a disposable test project, create the `records` table without `category`, insert a record and set `PRAGMA user_version = 1` before launch. The record should still be searchable and editable after opening the app.
