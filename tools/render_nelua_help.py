"""Build HelpBook assets from trusted Markdown sources without executing HTML or examples."""
import argparse
import json
from pathlib import Path
import re
import sys
from urllib.parse import unquote

if __name__ == "__main__":
    sys.path.insert(0, sys.argv.pop(1))  # isolated, hash-pinned dependencies from the PS wrapper

from markdown_it import MarkdownIt

GUIDES = {
    "language.md": ("nelua_language.html", "NeLua 语言入门"),
    "phone-project.md": ("nelua_project.html", "手机工程与打包"),
    "layout-reference.md": ("nelua_layout.html", "NeLua 布局属性参考"),
    "legacy-api.md": ("nelua_legacy.html", "Legacy 迁移对照"),
    "../ai/NELUA.md": ("nelua_ai.html", "NeLua AI 速查"),
}


def inline_runs(source, token, links):
    runs = []
    styles = [{}]
    for child in token.children:
        kind = child.type
        if kind in ("strong_open", "em_open", "link_open"):
            style = styles[-1].copy()
            if kind == "link_open":
                path, _, fragment = unquote(child.attrGet("href")).partition("#")
                target = path or source
                if target in GUIDES:
                    href = GUIDES[target][0] + ("#" + fragment if fragment else "")
                    links.add(href)
                    style["href"] = href
                else:
                    # Keep the old inert presentation for repository and web links.
                    style["code"] = True
            else:
                style["bold" if kind == "strong_open" else "italic"] = True
            styles.append(style)
        elif kind in ("strong_close", "em_close", "link_close"):
            styles.pop()
        elif kind in ("softbreak", "hardbreak"):
            runs.append({"text": " " if kind == "softbreak" else "\n", **styles[-1]})
        elif kind in ("text", "code_inline", "image"):
            if child.content:
                run = {"text": child.content, **styles[-1]}
                if kind == "code_inline":
                    run["code"] = True
                runs.append(run)
        else:
            raise ValueError(f"{source}: unsupported inline {kind}")
    return runs


def text_block(text, **style):
    return {"type": "text", "runs": [{"text": text, **style}]}


def code_block(language, source):
    return {"type": "code", "language": language, "source": source}


def chapter(anchor, title, blocks):
    return {"anchor": anchor, "title": title, "blocks": blocks}


def render(source, text, chapters, links):
    filename, guide_title = GUIDES[source]
    if source == "../ai/NELUA.md":
        chapters.add(filename)
        return [chapter("", guide_title, [
            text_block("复制整段 Markdown 给代码助手，适用于新引擎工程。"),
            code_block("markdown", text),
        ])]

    md = MarkdownIt("commonmark", {"html": False}).enable("table")
    tokens = md.parse(text)
    if not tokens or tokens[0].tag != "h1":
        raise ValueError(f"{source}: expected a guide title")
    lines = text.split("\n")
    result = []
    lists = []
    quoted = False
    stream = iter(tokens)
    for token in stream:
        kind = token.type
        if kind in ("heading_open", "paragraph_open"):
            inline = next(stream)
            if inline.type != "inline" or next(stream).type != kind.replace("_open", "_close"):
                raise ValueError(f"{source}: malformed {kind}")
            title = inline.content
            if token.tag in ("h1", "h2", "h3"):
                if token.level or not re.fullmatch(r"[\w 、（）-]+", title):
                    raise ValueError(f"{source}: unsupported chapter title {title!r}")
                anchor = "" if token.tag == "h1" else title.lower().replace(" ", "-")
                href = filename + ("#" + anchor if anchor else "")
                if href in chapters:
                    raise ValueError(f"Duplicate chapter {href}")
                chapters.add(href)
                blocks = []
                result.append(chapter(anchor, title, blocks))
                continue
            if title.startswith("<!-- 由 :runtime-host:renderLayoutReference ") and title.endswith("-->"):
                continue
            block = {"type": "text", "runs": inline_runs(source, inline, links)}
            if lists:
                current = lists[-1]
                block.update(style="item", prefix="  " * (len(lists) - 1) + current["marker"])
                current["marker"] = " " * len(current["marker"])
            elif quoted:
                block["style"] = "quote"
            elif kind == "heading_open":
                block["style"] = "heading"
            blocks.append(block)
        elif kind in ("ordered_list_open", "bullet_list_open"):
            start = token.attrGet("start")
            lists.append({"number": int(start) if start is not None else 1,
                          "delimiter": token.markup if kind == "ordered_list_open" else None})
        elif kind == "list_item_open":
            current = lists[-1]
            current["marker"] = f'{current["number"]}{current["delimiter"]} ' if current["delimiter"] else "• "
            current["number"] += 1
        elif kind == "list_item_close":
            continue
        elif kind in ("ordered_list_close", "bullet_list_close"):
            lists.pop()
        elif kind == "blockquote_open" and not quoted:
            quoted = True
        elif kind == "blockquote_close":
            quoted = False
        elif kind == "table_open":
            rows = []
            for part in stream:
                if part.type == "table_close":
                    break
                if part.type == "tr_open":
                    rows.append([])
                elif part.type == "inline":
                    rows[-1].append(inline_runs(source, part, links))
                elif part.type not in ("thead_open", "thead_close", "tbody_open", "tbody_close",
                                       "tr_close", "th_open", "th_close", "td_open", "td_close"):
                    raise ValueError(f"{source}: unsupported table structure {part.type}")
            blocks.append({"type": "table", "rows": rows})
        elif kind == "code_block":
            blocks.append(code_block("", token.content))
        elif kind == "fence":
            # CommonMark accepts unfinished fences that swallow later chapters.
            start, end = token.map
            closing = lines[end - 1].strip()
            if quoted:
                closing = closing.removeprefix(">").strip()
            if end <= start + 1 or not closing.startswith(token.markup) or closing.strip(token.markup[0]):
                raise ValueError(f"{source}:{start + 1}: unclosed code example")
            language = token.info.strip().split(maxsplit=1)
            blocks.append(code_block(language[0] if language else "", token.content))
        else:
            raise ValueError(f"{source}: unsupported block {kind}")
    return result


def labeled(label, value):
    return {"type": "text", "runs": [{"text": label, "bold": True}, {"text": "　" + value}]}


def api_reference(catalog):
    """Build human-facing entries from the exact catalog shipped for agents."""
    contexts = {"native": "原生页面", "page": "协程页面", "worker": "独立 Worker"}
    entries = sorted(catalog["apis"], key=lambda item: item["id"].casefold())
    intro = [text_block(f"收录 {len(entries)} 个接口与重载。仅列出已整理的契约。示例依赖对应的页面上下文和工程配置。")]
    for kind, description in catalog["contexts"].items():
        intro.append(labeled(contexts[kind], description))
    yield chapter("", "运行时 API", intro)
    anchors = set()
    for item in entries:
        anchor = item["id"].replace("#", "-")
        if anchor in anchors or not re.fullmatch(r"[A-Za-z0-9_.-]+", anchor):
            raise ValueError(f"Invalid API anchor {anchor}")
        anchors.add(anchor)
        name = item["id"].split("#")[0]
        title = item["signature"] if "#" in item["id"] else name
        scopes = "、".join(contexts[key] for key in item["contexts"])
        blocks = [text_block(item["signature"], code=True), labeled("适用环境", scopes),
                  labeled("调用方式", catalog["kinds"][item["kind"]])]
        for label, key in [("线程", "thread"), ("返回", "returns"), ("约束与失败", "errors")]:
            blocks.append(labeled(label, item[key]))
        blocks.append(code_block("lua", item["example"]))
        yield chapter(anchor, title, blocks)


def page(chapters):
    return json.dumps({"version": 1, "chapters": chapters}, ensure_ascii=False, separators=(",", ":")) + "\n"


def generate(root):
    chapters, links, pages = set(), set(), {}
    for source, (filename, _) in GUIDES.items():
        text = (root / "docs/manual" / source).read_bytes().decode("utf-8-sig")
        pages[Path(filename).with_suffix(".json").name] = page(render(source, text, chapters, links))
    if links - chapters:
        raise ValueError(f"Missing offline chapters: {sorted(links - chapters)}")
    catalog = json.loads((root / "docs/ai/api.json").read_text(encoding="utf-8"))
    pages["nelua_api.json"] = page(list(api_reference(catalog)))
    return pages


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("root", type=Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    directory = args.root / "apps/ide/src/main/assets/res/doc"
    pages = generate(args.root)
    if args.check and {p.name for p in directory.iterdir()} != set(pages):
        sys.exit("Expected exactly six native guide assets in res/doc")
    for filename, content in pages.items():
        asset = directory / filename
        if args.check:
            if not asset.exists() or asset.read_bytes() != content.encode("utf-8"):
                sys.exit(f"Stale {filename}. Run tools/render-nelua-help.ps1")
        else:
            asset.write_bytes(content.encode("utf-8"))
