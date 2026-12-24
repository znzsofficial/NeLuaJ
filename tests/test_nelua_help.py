"""Executed by tools/render-nelua-help.ps1 -Check."""
import json
from pathlib import Path
import sys
import unittest

sys.path[:0] = [sys.argv.pop(1), str(Path(__file__).resolve().parents[1] / "tools")]
from render_nelua_help import api_reference, page, render


class HelpTest(unittest.TestCase):
    def test_chapter_links_tables_and_fences(self):
        chapters, links = set(), set()
        book = render("language.md", r"""# Manual
## 示例 ID

| A | B |
| --- | --- |
| a\|b | [**jump**](#示例-id) |

~~~lua
print("<tag> [ref](language.md)")
  return 1

~~~
""", chapters, links)
        self.assertEqual({"nelua_language.html#示例-id"}, links)
        self.assertTrue(links <= chapters)
        self.assertEqual({"version": 1, "chapters": [
            {"anchor": "", "title": "Manual", "blocks": []},
            {"anchor": "示例-id", "title": "示例 ID", "blocks": [
                {"type": "table", "rows": [
                    [[{"text": "A"}], [{"text": "B"}]],
                    [[{"text": "a|b"}], [{"text": "jump", "bold": True, "href": "nelua_language.html#示例-id"}]],
                ]},
                {"type": "code", "language": "lua", "source": 'print("<tag> [ref](language.md)")\n  return 1\n\n'},
            ]},
        ]}, json.loads(page(book)))

    def test_only_bundled_links_can_navigate(self):
        book = render("language.md", """# Manual
<script>alert(1)</script>
[bad](javascript:evil) [out](https://example.org) [src](../../x.java)
![remote](https://example.org/a.png) [ok](layout-reference.md)
""", set(), set())
        runs = book[0]["blocks"][0]["runs"]
        self.assertEqual([{"text": "ok", "href": "nelua_layout.html"}], [run for run in runs if "href" in run])
        text = "".join(run["text"] for run in runs)
        self.assertIn("<script>alert(1)</script>", text)
        self.assertIn("out src remote ok", text)
        self.assertNotIn("https://", text)

    def test_list_prefixes_and_styles(self):
        book = render("language.md", """# Manual
#### Subheading

> *quote*\\
> `code`

3. first
   - nested
4. last
""", set(), set())
        heading, quote, *items = book[0]["blocks"]
        self.assertEqual("heading", heading["style"])
        self.assertEqual("quote", quote["style"])
        self.assertEqual([{"text": "quote", "italic": True}, {"text": "\n"}, {"text": "code", "code": True}],
                         quote["runs"])
        self.assertTrue(all(item["style"] == "item" for item in items))
        self.assertEqual(["3. ", "  • ", "4. "], [item["prefix"] for item in items])

    def test_ai_source_is_literal(self):
        source = "# Manual\r\n## Example\r\n```lua\r\n  print('<&>')\r\n```"
        book = render("../ai/NELUA.md", source, set(), set())
        self.assertEqual(1, len(book))
        self.assertEqual({"type": "code", "language": "markdown", "source": source}, book[0]["blocks"][-1])

    def test_api_overload_and_anchor_collision(self):
        item = dict(id="task.run#one", signature="task.run(fn)", contexts=["native"], kind="sync",
                    thread="main", returns="nil", errors="none", example="  task.run(fn)")
        catalog = dict(contexts={"native": "Example"}, kinds={"sync": "Sync"}, apis=[item])
        intro, entry = api_reference(catalog)
        self.assertEqual("", intro["anchor"])
        self.assertEqual("task.run-one", entry["anchor"])
        self.assertEqual(item["signature"], entry["title"])
        self.assertEqual({"type": "code", "language": "lua", "source": item["example"]}, entry["blocks"][-1])
        catalog["apis"].append(dict(item, id="task.run-one"))
        with self.assertRaisesRegex(ValueError, "Invalid API anchor"):
            list(api_reference(catalog))

    def test_invalid_documents(self):
        for source in ("## Missing", "# Manual\n## Repeat\n## repeat", "# Manual\n~~~lua\n## Missing",
                       "# Manual\n\n---", "# Manual\n> ## Nested"):
            with self.subTest(source=source), self.assertRaises(ValueError):
                render("language.md", source, set(), set())


if __name__ == "__main__":
    unittest.main()
