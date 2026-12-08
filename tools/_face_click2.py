import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

if "[class*=start]" not in s:
    s = s.replace('''      const cands = [...doc.querySelectorAll('a,li,div,span')].filter(e => {''',
'''      // 兜底：常见"开始/验证"类元素（按 class/id 命中）
      const auto = [...doc.querySelectorAll(
        '[class*="start"],[class*="verify"],[class*="begin"],[id*="start"],[id*="verify"],video,canvas'
      )];
      auto.slice(0, 4).forEach(e => { try { e.click(); clicked++; } catch (err) {} });

      const cands = [...doc.querySelectorAll('a,li,div,span')].filter(e => {''', 1)
    p.write_text(s, encoding="utf-8")
    print("JS_FACE_CONFIRM 加了 class/id 兜底点击")
