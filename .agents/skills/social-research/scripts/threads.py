#!/usr/bin/env python3
"""Threads 真机采集：按关键词搜索或扫首页推荐流，记录每条帖子的作者、正文、赞、回复、转发、分享。

主页用 profile 命令读：搜索结果里点作者名进主页，读头部与最近帖子，不用深链（深链只出浮层）。
  python3 threads.py profile "旅行" --n 2
  python3 threads.py profile "閱讀" --n 2 --skip-suspect
"""
import argparse, re, sys, time, urllib.parse
import adbui as A

PKG = "com.instagram.barcelona"


# 读屏时混进来的界面提示，不是帖子
NOT_POSTS = {"这是否与你的搜索相关？", "这是否与你的搜索相關？"}
SUSPECT = ("旅行社", "官方", "旗舰", "購買", "下單", "訂購", "課程", "招生", "報名", "合作邀約",
           "代理", "經銷", "官網", "蝦皮", "賣場", "shop", "store", "business", "預約", "索取")


def parse_posts(root, with_y=False):
    nodes = [(A.bounds(n), n) for n in root.iter("node")]
    ufi = [(b[1], n) for b, n in nodes if A.rid(n) == "feed_post_ufi_like_button"]
    posts = []
    for i, (y, like) in enumerate(sorted(ufi, key=lambda t: t[0])):
        lo = sorted(ufi, key=lambda t: t[0])[i - 1][0] if i else 0
        region = [(b, n) for b, n in nodes if lo + 100 < b[1] < y + 130]
        counts = {}
        for b, n in region:
            r = A.rid(n)
            m = re.match(r"(赞|回复|转发|分享)\s*(.*)", A.text_of(n))
            if r.startswith("feed_post_ufi") and m:
                counts[m.group(1)] = A.parse_count(m.group(2)) or 0
        author = ""
        for b, n in region:
            t = A.text_of(n)
            if t.endswith("发布了内容"):
                author = t[: -len("发布了内容")]
        # 日期在作者名同一行的右侧；串文里的「1/2」在正文区，不能当日期
        ab = next((b for b, n in region if A.text_of(n) == author), None)
        age = ""
        if ab:
            age = next((A.text_of(n) for b, n in region
                        if re.fullmatch(r"\d+(秒|分钟|小时|天|周)前?|\d{1,2}/\d{1,2}(/\d{2,4})?|昨天|前天|剛剛",
                                        A.text_of(n))
                        and ab[1] - 12 <= (b[1] + b[3]) // 2 <= ab[3] + 12 and b[0] >= ab[2] - 12), "")
        texts = [A.text_of(n) for b, n in region
                 if n.get("class", "").endswith("TextView") and len(A.text_of(n)) > 6
                 and not A.text_of(n).endswith("发布了内容") and "头像" not in A.text_of(n)
                 and A.text_of(n) not in (author, "更多选项")]
        body = max(texts, key=len) if texts else ""
        pinned = any(A.text_of(n) == "已置顶" for b, n in region)
        if not body and not counts:
            continue
        row = {"author": author, "age": age, "text": body, "likes": counts.get("赞", 0),
               "replies": counts.get("回复", 0), "reposts": counts.get("转发", 0), "shares": counts.get("分享", 0),
               "pinned": pinned}
        if with_y:
            row["y"] = y
        posts.append(row)
    return posts


def collect(kw, screens, mode):
    if mode == "search":
        A.open_link(PKG, "https://www.threads.com/search?q=" + urllib.parse.quote(kw) + "&serp_type=default")
    else:
        A.sh(f"adb shell am start --user 0 -n {PKG}/.mainactivity.BarcelonaActivity")
    time.sleep(3)
    # 骨架屏到出现帖子经常要 30 秒以上，等短了会把空页当结果。
    root = A.wait_until(lambda r: any(A.rid(n) == "feed_post_ufi_like_button" for n in r.iter("node")), timeout=45)
    seen, rows, ts = set(), [], int(time.time())
    for _ in range(screens):
        for p in parse_posts(root):
            # 同一条帖子会跨屏重复读到，作者名还常读空，按正文去重更能认出是同一条
            if not p["text"] or p["text"] in NOT_POSTS:
                continue
            k = p["text"][:40]
            if k in seen:
                continue
            seen.add(k)
            p.update(platform="threads", kw=kw, rank=len(rows) + 1, ts=ts)
            rows.append(p)
        A.swipe_up()
        root = A.dump()
    A.append("threads.jsonl", rows)
    return rows


def author_buttons(root):
    """搜索结果里作者名是一个 Button，同一条帖子另有一个「X发布了内容」的 View。"""
    named = {A.text_of(n)[: -len("发布了内容")] for n in root.iter("node")
             if n.get("content-desc", "").endswith("发布了内容")}
    out = []
    for n in root.iter("node"):
        t = A.text_of(n)
        if n.get("class", "").endswith("Button") and t in named:
            out.append((A.bounds(n)[1], t, n))
    return sorted(out, key=lambda x: x[0])


def is_profile(root):
    return any(A.rid(n) == "profile_screen_profile_settings" or re.search(r"位粉丝", A.text_of(n))
               for n in root.iter("node"))


def is_search(root):
    return not is_profile(root) and any(A.rid(n) == "serp_navigation_bar_menu_button" for n in root.iter("node"))


def clear_resolver():
    """小红书分身弹的「选择要使用的应用」会盖住 Threads。退回并把 Threads 拉回前台。"""
    root = A.dump()
    if not any(A.text_of(n) == "选择要使用的应用" for n in root.iter("node")):
        return False
    A.back()
    time.sleep(1.5)
    A.sh(f"adb shell am start -n {PKG}/.mainactivity.BarcelonaActivity")
    time.sleep(2.5)
    return True


def dump():
    """每次读屏先确认没有浮层，有就清掉再读。"""
    root = A.dump()
    if clear_resolver():
        root = A.dump()
    return root


def open_search(kw):
    url = "https://www.threads.com/search?q=" + urllib.parse.quote(kw) + "&serp_type=default"
    A.open_link(PKG, url)
    time.sleep(3)
    if clear_resolver() or not any(A.rid(n) == "feed_post_ufi_like_button" for n in A.dump().iter("node")):
        A.open_link(PKG, url)
        time.sleep(3)
        clear_resolver()
    return A.wait_until(lambda r: any(A.rid(n) == "feed_post_ufi_like_button" for n in r.iter("node")), timeout=30)


def parse_head(root):
    """主页头部：显示名、用户名、简介、外链、粉丝数，取标签行以上的文字。"""
    nodes = [(A.bounds(n), A.text_of(n)) for n in root.iter("node") if A.text_of(n)]
    chrome = {"返回", "搜索", "Instagram", "启用通知", "主页菜单", "头像", "关注", "发消息", "已置顶",
              "串文", "回复", "影音内容", "转发", "为你推荐"}
    tab_y = min([b[1] for b, t in nodes if t in ("串文", "回复", "影音内容", "转发")] or [1600])
    head = [t for b, t in sorted(nodes, key=lambda x: x[0][1]) if b[1] < tab_y and t not in chrome]
    followers = next((A.parse_count(m.group(1)) for t in head
                      for m in [re.search(r"([\d.,]+\s*[万KMkm]?)\s*位粉丝", t)] if m), None)
    username = next((t for t in head if re.fullmatch(r"[A-Za-z0-9._]{3,30}", t)), "")
    link = next((t for t in head if re.search(r"https?://|www\.|[a-z0-9-]+\.[a-z]{2,}(/|$)", t)
                 and " " not in t and "@" not in t), "")
    bio = max([t for t in head if len(t) > 15 and t not in (username, link)
               and not re.search(r"粉丝|浏览", t)] or [""], key=len)
    name = next((t for t in head if t not in (username, link, bio)
                 and not re.search(r"粉丝|浏览|^[\d,.]+$", t) and len(t) <= 40), "")
    return {"name": name, "username": username, "followers": followers, "bio": bio.strip(), "link": link,
            "head": head}


def read_posts(root, screens):
    """从当前屏往下翻，收集帖子和置顶标记；翻到没有新帖就停。"""
    posts, seen, empty = [], set(), -1
    for i in range(screens):
        if i:
            time.sleep(1.0)
            root = dump()
        fresh = 0
        for p in parse_posts(root, with_y=True):
            if not p["text"] and not p["author"]:
                continue
            k = (p["text"][:40], p["age"], p["likes"], p["replies"], p["shares"])
            if k in seen:
                continue
            seen.add(k)
            p.pop("y")
            posts.append(p)
            fresh += 1
        empty = empty + 1 if not fresh else 0
        if empty >= 3:
            break
        A.swipe_up()
    return posts


def cmd_profile(a):
    root = open_search(a.kw)
    if not any(A.rid(n) == "feed_post_ufi_like_button" for n in root.iter("node")):
        print("没读到搜索结果", a.kw, flush=True)
        return 1
    tried, done, attempts = set(), 0, 0
    for _ in range(30):
        if done >= a.n or attempts >= a.max_attempts:
            break
        if not is_search(root):
            root = open_search(a.kw)
        # 同屏里优先点赞数最高的那条帖子的作者，跳过池子里一堆几百粉的小号
        likes = {}
        for p in parse_posts(root):
            likes[p["author"]] = max(likes.get(p["author"], 0), p["likes"])
        cands = [(y, name, n) for y, name, n in author_buttons(root) if name not in tried]
        cands.sort(key=lambda t: -likes.get(t[1], -1))
        if not cands:
            A.swipe_up()
            root = dump()
            continue
        y, name, _ = cands[0]
        tried.add(name)
        attempts += 1
        # 搜索列表会在读完一个号之后重排，按名字重新定位再点，避免点到旁边的「更多选项」
        prof = None
        for _try in range(2):
            node = next((n for n in dump().iter("node")
                         if n.get("class", "").endswith("Button") and A.text_of(n) == name), None)
            if node is None:
                break
            A.tap_node(node)
            prof = A.wait_until(lambda r: any(re.search(r"位粉丝", A.text_of(n)) for n in r.iter("node")),
                                timeout=12)
            if any(re.search(r"位粉丝", A.text_of(n)) for n in prof.iter("node")):
                break
            A.back()
            time.sleep(1.2)
        if prof is None or not any(re.search(r"位粉丝", A.text_of(n)) for n in prof.iter("node")):
            print("没进到主页", name, flush=True)
            A.back()
            time.sleep(1.5)
            root = A.wait_until(is_search, timeout=12)
            continue
        head = parse_head(prof)
        if head["followers"] is None:
            time.sleep(1.5)
            head = parse_head(dump())
        followers = head["followers"] or 0
        suspect = bool(re.search("|".join(map(re.escape, SUSPECT)), head["bio"] + " " + head["link"], re.I))
        ok = a.min_followers <= followers <= a.max_followers and not (a.skip_suspect and suspect)
        posts = read_posts(prof, a.screens) if ok else []
        if not ok:
            why = "粉丝不在区间" if not (a.min_followers <= followers <= a.max_followers) else "像卖货号"
            print(f"跳过{why} @{head['username'] or name} 粉丝 {head['followers']} {head['bio'][:32]!r}", flush=True)
        else:
            rec = dict(platform="threads", kw=a.kw, ts=int(time.time()), suspect=suspect, **head, posts=posts)
            A.append("profiles.jsonl", [rec])
            likes = sorted(p["likes"] for p in posts)
            print(f"== {head['name']} @{head['username']} 粉丝 {followers} 帖 {len(posts)} "
                  f"赞中位 {likes[len(likes)//2] if likes else '-'} 最高 {likes[-1] if likes else '-'} "
                  f"{'SUSPECT' if suspect else ''}", flush=True)
            print(f"   简介 {head['bio'][:90]!r}", flush=True)
            for p in posts[:15]:
                print(f"   {p['likes']:>6} 赞 {p['replies']:>4} 回 {p['shares']:>5} 分享 {p['age']:>8} "
                      f"{'[置顶]' if p['pinned'] else ''}{p['text'][:60]!r}", flush=True)
            done += 1
        A.back()
        time.sleep(1.5)
        root = A.wait_until(is_search, timeout=12)
    print(f"完成 {done} 个账号，试了 {attempts} 个", flush=True)


def main():
    argv = sys.argv[1:]
    if argv and argv[0] == "profile":
        q = argparse.ArgumentParser(prog="threads.py profile")
        q.add_argument("kw")
        q.add_argument("--n", type=int, default=3, help="读几个账号")
        q.add_argument("--screens", type=int, default=9, help="每个主页翻几屏")
        q.add_argument("--skip-suspect", action="store_true", help="跳过简介像卖货或官方的号")
        q.add_argument("--min-followers", type=int, default=1000)
        q.add_argument("--max-followers", type=int, default=100000)
        q.add_argument("--max-attempts", type=int, default=10)
        a = q.parse_args(argv[1:])
        A.wake()
        return cmd_profile(a)
    p = argparse.ArgumentParser(epilog="主页采集请用: threads.py profile <词> [--n 3] [--skip-suspect]")
    p.add_argument("kw", nargs="?", default="feed", help="搜索词；写 feed 则扫首页推荐流")
    p.add_argument("--screens", type=int, default=6)
    a = p.parse_args()
    A.wake()
    rows = collect(a.kw, a.screens, "feed" if a.kw == "feed" else "search")
    for r in rows:
        print(f"{r['likes']:>6} 赞 {r['replies']:>4} 回 {r['reposts']:>4} 转 {r['shares']:>5} 分享 @{r['author']} {r['age']} {r['text'][:50]!r}")


if __name__ == "__main__":
    main()
