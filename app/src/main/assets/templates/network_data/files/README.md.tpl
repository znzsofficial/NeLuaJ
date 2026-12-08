# {{appNameText}}

网络数据 / Network data · `{{packageNameText}}`

## 从这里开始 / Start here

在 NeLuaJ+ 中打开工程根目录并运行 `main.lua`，也可从「打包 APK」打开 Builder，导出并安装 APK。当前主题：`{{themeNameText}}`（Material 3 / 动态色）。

Open the project root in NeLuaJ+ and run `main.lua`, or choose **Build APK** to open Builder, then export and install the APK. The app opens `app/example.json` locally. Enter your own HTTPS endpoint and tap **Load feed** to fetch it. **Retry last load** repeats the last submitted source even if you edit the field. **Use example** clears the field and restores the bundled feed.

应用声明 `INTERNET` 权限，供主动加载 HTTPS 数据使用。打开应用时只读取本地示例，项目不附带任何第三方接口地址。The APK declares `INTERNET` so a URL you enter can work; there is no network request at startup and no bundled third-party endpoint.

## JSON 格式 / Payload contract

Both the example file and an HTTP 2xx response use the same JSON object:

```json
{
  "items": [
    { "title": "Spring seed swap", "summary": "Saturday at 10:00 in the potting shed." },
    { "title": "Watering rota" }
  ]
}
```

- `items` is required and must be an array of at most 40 objects. Use `{"items":[]}` to show the empty state.
- Each item requires a nonblank string `title` (up to 480 bytes) and may have a string `summary` (up to 1,600 bytes). Additional or repeated fields, `null`, and other types are rejected. Leading and trailing whitespace in display text is trimmed; text is displayed without markup.
- Serve the JSON as UTF-8. The loader issues a GET with `Accept: application/json`, uses normal TLS certificate and hostname verification, and allows only HTTPS redirects. It limits the whole call to 12 seconds and the body to 128 KiB, including after decompression.
- The URL field accepts an `https://` URL up to 4,096 bytes, with no embedded username or password.

示例文件与服务端响应共用同一格式。`items` 必须是数组；每项需要非空的 `title` 字符串，`summary` 字符串可省略。空列表返回 `{"items":[]}`。

## 修改位置 / Where to edit

- `app/example.json`: edit the offline feed shown on startup.
- `app/request.lua`: change the request headers, time limit or body limit. Keep request execution on the IO worker.
- `app/feed.lua`: change the JSON contract and validation limits.
- `app/state.lua`: change when a source is loaded, retried or cancelled. Only the current load can update the screen.
- `main.lua`, `res/layout/main.lua`, `res/layout/row.lua`: wire the controls and edit the page or row layout.
- `res/string/init.lua`, `res/string/zh.lua`: edit the English fallback and Chinese labels. Change `app_name` or `NeLuaJ_Theme` in `init.lua` to rename the app or change its theme.
