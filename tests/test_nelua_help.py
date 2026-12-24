"""Executed by tools/render-nelua-help.ps1 -Check."""
from pathlib import Path
import sys
import unittest

sys.path[:0] = [sys.argv.pop(1), str(Path(__file__).resolve().parents[1] / "tools")]
from render_nelua_help import render


class HelpTest(unittest.TestCase):
    def test_chapter_links_tables_and_fences(self):
        chapters, links = set(), set()
        html = render("language.md", r"""# Manual
## 示例 ID

| A | B |
| --- | --- |
| a\|b | [**jump**](#示例-id) |

~~~lua
print("<tag> [ref](language.md)")
~~~
""", chapters, links)
        self.assertEqual({"nelua_language.html#示例-id"}, links)
        self.assertTrue(links <= chapters)
        self.assertIn('<h2 id="示例-id">示例 ID</h2>', html)
        self.assertIn('<div class="table-wrapper"><table>', html)
        self.assertIn('<td>a|b</td>', html)
        self.assertIn('<strong>jump</strong>', html)
        self.assertIn('<pre><code class="language-lua">print(&quot;&lt;tag&gt; [ref](language.md)&quot;)', html)

    def test_only_bundled_links_can_navigate(self):
        html = render("language.md", """# Manual
<script>alert(1)</script>
[bad](javascript:evil) [out](https://example.org) [src](../../x.java)
![remote](https://example.org/a.png) [ok](layout-reference.md)
""", set(), set())
        self.assertNotIn("<script", html)
        self.assertNotIn("<img", html)
        self.assertEqual(1, html.count('href='))
        self.assertIn('href="nelua_layout.html"', html)
        with self.assertRaises(ValueError):
            render("language.md", "# Manual\n## Repeat\n## repeat", set(), set())
        with self.assertRaises(ValueError):
            render("language.md", "# Manual\n~~~lua\n## Missing", set(), set())


if __name__ == "__main__":
    unittest.main()
