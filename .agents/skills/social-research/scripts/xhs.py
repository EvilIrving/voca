#!/usr/bin/env python3
"""小红书真机采集：搜索结果卡片、相关词扩词、笔记详情、自己主页数据。"""
import argparse, re, sys, time, urllib.parse
import adbui as A

PKG = "com.xingin.xhs"


def ensure_app():
    # 手机装了分身，深链会弹「选择要使用的应用」，固定选主应用。
    root = A.dump()
    if any(A.text_of(n) == "选择要使用的应用" for n in root.iter("node")):
        for m in root.iter("node"):
            if A.rid(m) == "main":
                b = A.bounds(m)
                A.tap((b[0] + b[2]) // 2, (b[1] + b[3]) // 2 - 40)
                time.sleep(4)
                return


def open_search(kw):
    A.open_link(PKG, "xhsdiscover://search/result?keyword=" + urllib.parse.quote(kw))
    time.sleep(3)
    ensure_app()
    time.sleep(2)


def parse_cards(root):
    """卡片容器：标题 TextView，加一个 LinearLayout 依次装作者、日期、点赞数。"""
    cards = []
    for n in root.iter("node"):
        kids = list(n)
        titles = [k for k in kids if k.get("class", "").endswith("TextView") and len(A.text_of(k)) > 4]
        info = [k for k in kids if k.get("class", "").endswith("LinearLayout")]
        if not titles or not info:
            continue
        texts = [A.text_of(t) for t in info[0].iter("node") if t is not info[0] and A.text_of(t)]
        if len(texts) < 2:
            continue
        last = texts[-1]
        likes = A.parse_count(last)
        if likes is None and last == "赞":
            likes = 0
        meta = texts[:-1] if likes is not None else texts
        duration = next((A.text_of(k) for k in kids if re.fullmatch(r"\d+:\d{2}", A.text_of(k))), None)
        cards.append({"title": A.text_of(titles[0]), "author": meta[0] if meta else "",
                      "date": meta[1] if len(meta) > 1 else "", "likes": likes,
                      "video": duration is not None, "duration": duration})
    return cards


def parse_related(root):
    items = sorted((A.bounds(n)[1], A.text_of(n)) for n in root.iter("node") if A.text_of(n))
    out, on = [], False
    for _, t in items:
        if t in ("相关搜索", "大家都在搜", "猜你想搜"):
            on = True
        elif on and 2 <= len(t) <= 14 and not re.fullmatch(r"[\d万.:\-]+", t):
            out.append(t)
        elif on and len(t) > 30:
            on = False
    return out


def switch_tab(name):
    for n in A.dump().iter("node"):
        if A.text_of(n) == name and A.bounds(n)[1] < 560:
            A.tap_node(n)
            time.sleep(2.5)
            return
    print(f"没找到「{name}」标签，仍在当前 tab 上读，记下的 tab 字段会与实际不符", file=sys.stderr)


def search(kw, screens, tab):
    open_search(kw)
    if tab != "综合":
        switch_tab(tab)
    seen, rows, related, ts = set(), [], [], int(time.time())
    for _ in range(screens):
        root = A.dump()
        for c in parse_cards(root):
            k = (c["title"], c["author"])
            if k not in seen:
                seen.add(k)
                c.update(platform="xhs", kw=kw, tab=tab, rank=len(rows) + 1, ts=ts)
                rows.append(c)
        related += [r for r in parse_related(root) if r not in related]
        A.swipe_up()
    A.append("xhs.jsonl", rows)
    A.append("keywords.jsonl", [{"platform": "xhs", "kw": kw, "related": related, "ts": ts}])
    return rows, related


def cmd_search(a):
    rows, related = search(a.kw, a.screens, a.tab)
    for r in rows:
        print(f"{r['likes'] if r['likes'] is not None else '-':>6} {'V' if r['video'] else 'I'} {r['title'][:50]}  @{r['author']} {r['date']}")
    print("相关词:", " | ".join(related))


def cmd_crawl(a):
    queue, done = list(a.seeds), set()
    while queue and len(done) < a.budget:
        kw = queue.pop(0)
        if kw in done:
            continue
        done.add(kw)
        rows, related = search(kw, a.screens, "综合")
        print(f"[{len(done)}/{a.budget}] {kw}: {len(rows)} 条，相关词 {len(related)} 个", flush=True)
        queue += [r for r in related if r not in done and r not in queue]


def cmd_note(a):
    """打开搜索结果里标题以 a.title 开头的笔记，读正文、互动数与前排评论。"""
    open_search(a.kw)
    target = None
    for _ in range(5):
        target = next((n for n in A.dump().iter("node") if A.text_of(n).startswith(a.title[:10])), None)
        if target is not None:
            break
        A.swipe_up()
    if target is None:
        print("前 5 屏没有这条笔记", file=sys.stderr)
        return 1
    b = A.bounds(target)
    A.tap((b[0] + b[2]) // 2, (b[1] + b[3]) // 2 - 200)
    time.sleep(3)
    flat, seen = [], set()
    for _ in range(a.screens):
        for _, t in sorted((A.bounds(n)[1], A.text_of(n)) for n in A.dump().iter("node") if A.text_of(n)):
            if t not in seen:
                seen.add(t)
                flat.append(t)
        A.swipe_up()
    A.append("xhs_notes.jsonl", [{"kw": a.kw, "title": a.title, "ts": int(time.time()), "texts": flat}])
    print("\n".join(flat))
    A.back()


def cmd_me(a):
    A.sh(f"adb shell am start --user 0 -n {PKG}/.index.v2.IndexActivityV2")
    time.sleep(3)
    ensure_app()
    for n in A.dump().iter("node"):
        if A.text_of(n) == "我" and A.bounds(n)[1] > 2000:
            A.tap_node(n)
            break
    time.sleep(3)
    seen = set()
    for _ in range(a.screens):
        for c in parse_cards(A.dump()):
            if c["title"] not in seen:
                seen.add(c["title"])
                print(f"{c['likes'] if c['likes'] is not None else '-':>6} {'V' if c['video'] else 'I'} {c['title'][:50]}")
        A.swipe_up()


def parse_users(root):
    """用户 tab：作者名、「粉丝 N」、简介或小红书号依次排在同一列。"""
    col = sorted((A.bounds(n)[1], A.text_of(n)) for n in root.iter("node")
                 if A.text_of(n) and A.bounds(n)[0] == 240 and n.get("class", "").endswith("TextView"))
    out = []
    for i, (_, t) in enumerate(col):
        if t.startswith("粉丝 ") and i:
            followers = A.parse_count(t[3:])
            extra = []
            for _, u in col[i + 1:i + 3]:
                if u.startswith("粉丝 "):
                    break
                extra.append(u)
            out.append({"name": col[i - 1][1], "followers": followers,
                        "bio": next((e for e in extra if not e.startswith("小红书号") and e != "发过相关笔记"), "")})
    return out


def cmd_users(a):
    open_search(a.kw)
    switch_tab("用户")
    time.sleep(2)
    seen, rows, ts = set(), [], int(time.time())
    for _ in range(a.screens):
        for u in parse_users(A.dump()):
            if u["name"] not in seen:
                seen.add(u["name"])
                u.update(platform="xhs", kw=a.kw, ts=ts)
                rows.append(u)
        A.swipe_up()
    A.append("accounts.jsonl", rows)
    for r in rows:
        print(f"{r['followers'] if r['followers'] is not None else '-':>8} {r['name']}  {r['bio'][:40]}")


def cmd_profile(a):
    """从某个词的用户 tab 点进账号主页，读头部数字与前几屏笔记的赞数。"""
    open_search(a.kw)
    switch_tab("用户")
    time.sleep(2)
    target = None
    for _ in range(4):
        target = next((n for n in A.dump().iter("node") if A.text_of(n) == a.name), None)
        if target is not None:
            break
        A.swipe_up()
    if target is None:
        print("没找到账号", a.name, file=sys.stderr)
        return 1
    A.tap_node(target)
    time.sleep(4)
    head, cards, seen = [], [], set()
    for i in range(a.screens):
        root = A.dump()
        if i == 0:
            head = [A.text_of(n) for n in root.iter("node") if A.text_of(n) and A.bounds(n)[1] < 1100]
        for c in parse_cards(root):
            if c["title"] not in seen:
                seen.add(c["title"])
                cards.append(c)
        A.swipe_up()
    A.append("profiles.jsonl", [{"platform": "xhs", "name": a.name, "kw": a.kw, "head": head, "cards": cards, "ts": int(time.time())}])
    print("头部:", " | ".join(head[:24]))
    for c in cards:
        print(f"{c['likes'] if c['likes'] is not None else '-':>6} {'V' if c['video'] else 'I'} {c['date']:>10} {c['title'][:44]}")
    A.back(); A.back()


def parse_cards_desc(root):
    """主页宫格的卡片把标题、作者、赞数都写在 content-desc 里：笔记,标题,来自作者,3759赞，..."""
    out = []
    for n in root.iter("node"):
        m = re.match(r"^(笔记|视频),(.*),来自(.*?),([\d.]+万?)赞", n.get("content-desc", ""), re.S)
        if m:
            out.append({"title": m.group(2).strip(), "author": m.group(3), "date": "", "likes": A.parse_count(m.group(4)),
                        "video": m.group(1) == "视频", "duration": None})
    return out


def read_profile(screens):
    head, cards, seen = [], [], set()
    for i in range(screens):
        root = A.dump()
        if i == 0:
            head = [A.text_of(n) for n in root.iter("node") if A.text_of(n) and A.bounds(n)[1] < 1000]
        for c in parse_cards_desc(root) + parse_cards(root):
            if c["title"] not in seen:
                seen.add(c["title"])
                cards.append(c)
        A.swipe_up()
    return head, cards


def cmd_deep(a):
    """在某个词的用户 tab 里，把粉丝量落在区间内的账号逐个点进主页读头部与笔记赞数。"""
    open_search(a.kw)
    switch_tab("用户")
    time.sleep(2)
    done, count = set(), 0
    for _ in range(a.pages):
        users = parse_users(A.dump())
        todo = [u for u in users if u["name"] not in done and u["followers"] is not None
                and a.min_followers <= u["followers"] <= a.max_followers]
        for u in todo:
            if count >= a.top:
                return
            node = next((n for n in A.dump().iter("node") if A.text_of(n) == u["name"]), None)
            done.add(u["name"])
            if node is None:
                continue
            A.tap_node(node)
            time.sleep(4)
            head, cards = read_profile(a.screens)
            A.append("profiles.jsonl", [{"platform": "xhs", "name": u["name"], "followers": u["followers"], "bio": u["bio"],
                                         "kw": a.kw, "head": head, "cards": cards, "ts": int(time.time())}])
            likes = sorted(c["likes"] for c in cards if c["likes"] is not None)
            print(f"== {u['name']} 粉丝 {u['followers']} 笔记 {len(cards)} 赞中位 {likes[len(likes)//2] if likes else '-'} 最高 {likes[-1] if likes else '-'} | {' / '.join(h for h in head if len(h) < 30)[:150]}", flush=True)
            for c in cards[:6]:
                print(f"   {c['likes'] if c['likes'] is not None else '-':>6} {c['date']:>8} {c['title'][:40]}", flush=True)
            count += 1
            A.back()
            time.sleep(2)
        A.swipe_up()


def pick_card(root, done):
    """综合结果里挑赞最高的一条：作者还没读过、名字不为空、标题够长。"""
    cards = [c for c in parse_cards(root) if c["author"] and c["author"] not in done and len(c["title"]) > 4]
    return max(cards, key=lambda c: c["likes"] or 0) if cards else None


def author_node(root, name):
    """笔记页顶部：作者名可能是一行「作者XXX」，也可能只剩名字，退路是「关注」左边那个。"""
    top = [n for n in root.iter("node") if A.text_of(n) and A.bounds(n)[1] < 380]
    for want in (name, "作者" + name):
        hit = next((n for n in top if A.text_of(n) == want), None)
        if hit is not None:
            return hit
    hit = next((n for n in top if name in A.text_of(n)), None)
    if hit is not None:
        return hit
    follow = next((n for n in top if A.text_of(n) == "关注"), None)
    if follow is None:
        return None
    fx, fy = A.bounds(follow)[0], sum(A.bounds(follow)[1::2]) / 2
    left = [n for n in top if n.get("class", "").endswith("TextView") and A.bounds(n)[2] <= fx
            and abs(sum(A.bounds(n)[1::2]) / 2 - fy) < 60]
    return max(left, key=lambda n: A.bounds(n)[2]) if left else None


def cmd_content_profiles(a):
    """综合结果反查：点进高赞普通笔记，再由笔记顶部进作者主页。用户 tab 搜商业词全是机构，个人号只在内容流里。"""
    open_search(a.kw)
    time.sleep(2)
    done = {p.get("name") for p in A.load("profiles.jsonl")}
    rows, fails, tries, idle = [], 0, 0, 0
    while len(rows) < a.top and fails < 2 and tries < a.top * 4 and idle < 6:
        tries += 1
        root = A.dump()
        card = pick_card(root, done)
        if card is None:
            idle += 1
            A.swipe_up()
            continue
        idle, done = 0, done | {card["author"]}
        title = next((n for n in root.iter("node") if A.text_of(n) == card["title"]), None)
        if title is None:
            fails += 1
            continue
        b = A.bounds(title)
        A.tap((b[0] + b[2]) // 2, max(160, (b[1] + b[3]) // 2 - 200))
        time.sleep(3)
        node = author_node(A.dump(), card["author"])
        if node is None:
            fails += 1
            print(f"笔记页顶部没找到作者 {card['author']}，退回", file=sys.stderr, flush=True)
            A.back()
            time.sleep(2)
            continue
        b = A.bounds(node)
        A.tap(b[0] + 80 if b[2] - b[0] > 400 else (b[0] + b[2]) // 2, (b[1] + b[3]) // 2)
        time.sleep(4)
        head, cards = read_profile(a.screens)
        A.back()
        time.sleep(2)
        A.back()
        time.sleep(2)
        followers = next((A.parse_count(t[:-2]) for t in head if t.endswith("粉丝")), None)
        if followers is None:
            fails += 1
            print(f"{card['author']}：主页头部没读到粉丝数", file=sys.stderr, flush=True)
            continue
        fails = 0
        if not a.min_followers <= followers <= a.max_followers:
            print(f"-- {card['author']} 粉丝 {followers} 不在区间，跳过", flush=True)
            continue
        likes = sorted(c["likes"] for c in cards if c["likes"] is not None)
        A.append("profiles.jsonl", [{"platform": "xhs", "name": card["author"], "followers": followers,
                                     "source": "content", "kw": a.kw, "note": card["title"],
                                     "note_likes": card["likes"], "head": head, "cards": cards,
                                     "ts": int(time.time())}])
        rows.append(card["author"])
        print(f"== {card['author']} 粉丝 {followers} 笔记 {len(cards)} 赞中位 {likes[len(likes)//2] if likes else '-'} 最高 {likes[-1] if likes else '-'} | 来自《{card['title'][:30]}》{card['likes']} 赞", flush=True)
        for c in cards[:6]:
            print(f"   {c['likes'] if c['likes'] is not None else '-':>6} {c['date']:>8} {c['title'][:40]}", flush=True)
    print(f"完成 {a.kw}：写入 {len(rows)} 个个人号", flush=True)
    return 0


def main():
    p = argparse.ArgumentParser()
    s = p.add_subparsers(dest="cmd", required=True)
    x = s.add_parser("search"); x.add_argument("kw"); x.add_argument("--screens", type=int, default=6); x.add_argument("--tab", default="综合"); x.set_defaults(f=cmd_search)
    x = s.add_parser("crawl"); x.add_argument("seeds", nargs="+"); x.add_argument("--budget", type=int, default=12); x.add_argument("--screens", type=int, default=5); x.set_defaults(f=cmd_crawl)
    x = s.add_parser("note"); x.add_argument("kw"); x.add_argument("title"); x.add_argument("--screens", type=int, default=3); x.set_defaults(f=cmd_note)
    x = s.add_parser("users"); x.add_argument("kw"); x.add_argument("--screens", type=int, default=3); x.set_defaults(f=cmd_users)
    x = s.add_parser("profile"); x.add_argument("kw"); x.add_argument("name"); x.add_argument("--screens", type=int, default=3); x.set_defaults(f=cmd_profile)
    x = s.add_parser("deep"); x.add_argument("kw"); x.add_argument("--min-followers", type=int, default=200); x.add_argument("--max-followers", type=int, default=30000); x.add_argument("--top", type=int, default=5); x.add_argument("--pages", type=int, default=3); x.add_argument("--screens", type=int, default=2); x.set_defaults(f=cmd_deep)
    x = s.add_parser("content-profiles"); x.add_argument("kw"); x.add_argument("--top", type=int, default=3); x.add_argument("--min-followers", type=int, default=500); x.add_argument("--max-followers", type=int, default=30000); x.add_argument("--screens", type=int, default=3); x.set_defaults(f=cmd_content_profiles)
    x = s.add_parser("me"); x.add_argument("--screens", type=int, default=3); x.set_defaults(f=cmd_me)
    a = p.parse_args()
    A.wake()
    sys.exit(a.f(a) or 0)


if __name__ == "__main__":
    main()
