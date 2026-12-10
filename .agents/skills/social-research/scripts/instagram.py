#!/usr/bin/env python3
"""Instagram 真机采集：话题页读详情，主页读头部与宫格。

话题页宫格里只有 Reels 的播放量，点赞要进详情才有，所以用连续上滑读详情。
主页用 deep link 打开（是整页，不是浮层），不用点作者名。
"""
import argparse, re, sys, time, urllib.parse
import adbui as A

PKG = "com.instagram.android"


def ensure_app():
    """手机装了双开，深链会弹「选择要使用的应用」，固定选 Instagram 主应用而不是 Ⅱ· 分身。"""
    root = A.dump()
    if not any(A.text_of(n) == "选择要使用的应用" for n in root.iter("node")):
        return False
    for n in root.iter("node"):
        if A.text_of(n) == "Instagram":
            A.tap_node(n)
            time.sleep(5)
            return True
    return False


COUNT_RE = re.compile(r"^([\d.,]+\s*[万千KkMmWw]?)\s*(帖子|粉丝|关注|posts|followers|following)$", re.I)
GRID_RE = re.compile(r"^(?P<owner>.*?)的(?P<what>.+?)，第(?P<row>\d+)行，第(?P<col>\d+)列$")
VIEW_RE = re.compile(r"([\d.,]+\s*[万千KkMm]?)\s*(?:次播放|播放|views?)")


def parse_header(root):
    """主页头部：昵称、用户名、简介、帖子数/粉丝/关注、认证、按钮文字。"""
    head, info = [], {"name": "", "username": "", "bio": "", "posts": None,
                      "followers": None, "following": None, "verified": False, "buttons": []}
    for n in root.iter("node"):
        t = A.text_of(n)
        if not t:
            continue
        head.append(t)
        m = COUNT_RE.match(t)
        if m:
            key = {"帖子": "posts", "粉丝": "followers", "关注": "following"}.get(
                m.group(2), m.group(2).lower())
            info[key] = A.parse_count(m.group(1))
        if A.rid(n) == "action_bar_title" and not info["username"]:
            info["username"] = t
        if A.rid(n) in ("profile_header_full_name", "profile_header_full_name_above_vanity"):
            info["name"] = t
        if A.rid(n) == "profile_header_username":
            info["username"] = info["username"] or t
        if A.rid(n) == "profile_header_biography":
            info["bio"] = t
        if "已认证" in t or "Verified" in t:
            info["verified"] = True
    if not info["bio"]:
        # 新版头部不给 biography 的 resource-id，但简介固定排在粉丝关注计数之后、
        # 「查看翻译」与「xx.com和另N条」外链之前，按位置取比按长度猜稳。
        tail = head[head.index("关注") + 1:] if "关注" in head else []
        for t in tail:
            if t in ("帖子", "粉丝", "关注", "AI 生成主页") or "查看翻译" in t or "和另" in t:
                continue
            if len(t) > 3:
                info["bio"] = t
                break
    info["head"] = head
    return info


def parse_grid(root):
    """宫格卡片：content-desc 形如「用户名16张照片，第1行，第1列」或「用户名 Reels，第2行，第1列」。"""
    out = []
    for n in root.iter("node"):
        d = n.get("content-desc") or ""
        m = GRID_RE.match(d.strip())
        if not m:
            continue
        what = m.group("what").strip()
        cnt = re.search(r"(\d+)\s*(张照片|个视频)", what)
        kind = "reel" if "Reels" in what else ("video" if "视频" in what else "photo")
        vm = VIEW_RE.search(what)
        out.append({
            "what": what, "kind": kind,
            "photos": int(cnt.group(1)) if cnt else None,
            "videos": int(cnt.group(1)) if cnt and cnt.group(2) == "个视频" else None,
            "views": A.parse_count(vm.group(1)) if vm else None,
            "row": int(m.group("row")), "col": int(m.group("col")),
            "pinned": "置顶" in d,
        })
    return out


def read_profile(username, screens=3):
    A.open_link(PKG, "https://www.instagram.com/" + urllib.parse.quote(username) + "/")
    time.sleep(5)
    ensure_app()
    root = A.wait_until(
        lambda r: any(GRID_RE.match((n.get("content-desc") or "").strip()) for n in r.iter("node")),
        timeout=30)
    info = parse_header(root)
    cards, seen = [], set()
    for _ in range(screens):
        for c in parse_grid(A.dump()):
            k = (c["what"], c["kind"], c["row"], c["col"], c["views"])
            if k in seen:
                continue
            seen.add(k)
            cards.append(c)
        A.swipe_up(pause=1.5)
    row = {"platform": "instagram", "name": info["name"] or info["username"] or username,
           "username": info["username"] or username, "followers": info["followers"],
           "following": info["following"], "posts": info["posts"], "bio": info["bio"],
           "verified": info["verified"], "head": info["head"], "cards": cards,
           "ts": int(time.time())}
    A.append("profiles.jsonl", [row])
    return row


PROFILE_HELP = "profile <用户名> [--screens 3]"



def parse_detail(root):
    author = caption = ""
    likes = reposts = comments = None
    kind = "post"
    for n in root.iter("node"):
        r, t = A.rid(n), A.text_of(n)
        if r in ("clips_author_username", "row_feed_photo_profile_name"):
            author = t
        m = re.match(r"点赞数为\s*([\d,.万千KkMm]+)", t)
        if m:
            likes = A.parse_count(m.group(1))
        m = re.match(r"已转发(\d+)次", t)
        if r == "repost_count" and m:
            reposts = int(m.group(1))
        m = re.match(r"评论数为\s*([\d,.万千KkMm]+)", t)
        if m:
            comments = A.parse_count(m.group(1))
        if "Reels" in t and "双击即可播放" in t:
            kind = "reel"
        if n.get("class", "").endswith("ViewGroup") and len(t) > 20 and "Reels" not in t and "头像" not in t:
            if len(t) > len(caption):
                caption = t
    return {"author": author, "text": caption, "likes": likes, "reposts": reposts, "comments": comments, "kind": kind}


def collect(tag, count):
    A.open_link(PKG, "https://www.instagram.com/explore/tags/" + urllib.parse.quote(tag) + "/")
    time.sleep(6)
    root = A.wait_until(lambda r: any(A.rid(n) == "grid_card_layout_container" for n in r.iter("node")), timeout=40)
    card = next((n for n in root.iter("node") if A.rid(n) == "grid_card_layout_container"), None)
    if card is None:
        print(f"话题 #{tag} 的宫格没读到，可能是空话题、被挡或没加载完", file=sys.stderr)
        return []
    A.tap_node(card)
    time.sleep(4)
    rows, seen, ts = [], set(), int(time.time())
    for _ in range(count):
        d = parse_detail(A.dump())
        k = (d["author"], d["text"][:30])
        if d["author"] and k not in seen:
            seen.add(k)
            d.update(platform="instagram", kw=tag, rank=len(rows) + 1, ts=ts)
            rows.append(d)
        A.swipe_up(pause=2.5)
    A.append("instagram.jsonl", rows)
    A.back(); A.back()
    return rows


def main():
    A.wake()
    if len(sys.argv) > 1 and sys.argv[1] == "profile":
        p = argparse.ArgumentParser(prog="instagram.py profile")
        p.add_argument("names", nargs="+", help="用户名，不带 @，可多个")
        p.add_argument("--screens", type=int, default=3, help="读几屏宫格")
        a = p.parse_args(sys.argv[2:])
        for name in a.names:
            r = read_profile(name.lstrip("@"), a.screens)
            kinds = [c["kind"] for c in r["cards"]]
            print(f"@{r['username']} 粉丝{r['followers']} 帖子{r['posts']} 关注{r['following']} "
                  f"宫格{len(r['cards'])}条(Reels {kinds.count('reel')}/图 {kinds.count('photo')}) "
                  f"播放{[c['views'] for c in r['cards'] if c['views'] is not None]})")
            print(f"  简介：{r['bio'][:120]!r}")
        return
    p = argparse.ArgumentParser()
    p.add_argument("tag", help="话题，不带 #")
    p.add_argument("--count", type=int, default=10)
    a = p.parse_args()
    if a.tag.startswith("#"):
        a.tag = a.tag[1:]
    for r in collect(a.tag, a.count):
        print(f"{r['likes'] if r['likes'] is not None else '-':>7} 赞 {r['reposts'] if r['reposts'] is not None else '-':>5} 转 {r['kind']:5} @{r['author']} {r['text'][:60]!r}")


if __name__ == "__main__":
    main()
