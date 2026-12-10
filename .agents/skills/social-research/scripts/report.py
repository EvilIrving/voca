#!/usr/bin/env python3
"""把 growth/data 下各平台的采样汇总成选题依据。用法：report.py xhs | threads | instagram | accounts"""
import argparse, re, statistics, sys, time
from collections import defaultdict
import adbui as A

DATA_FILE = None
SINCE = UNTIL = None

# 读屏时混进来的界面提示，不是帖子
NOT_POSTS = {"这是否与你的搜索相关？", "这是否与你的搜索相關？", ""}
# 主页读屏偶尔把返回、更多这类控件当成账号名写进 profiles.jsonl
UI_LABELS = {"返回", "更多", "关注", "粉丝", "发私信", "主页", "已关注"}


def med(xs):
    return int(statistics.median(xs)) if xs else 0


def dedupe(rows, keyf):
    seen = {}
    for r in rows:
        k = keyf(r)
        if k not in seen or (r.get("likes") or 0) > (seen[k].get("likes") or 0):
            seen[k] = r
    return list(seen.values())


def load(name):
    rows = A.load(DATA_FILE or name)
    if SINCE is not None:
        rows = [r for r in rows if (r.get("ts") or 0) >= SINCE]
    if UNTIL is not None:
        rows = [r for r in rows if (r.get("ts") or 0) < UNTIL]
    return rows


def arg_date(s):
    """2026-12-09 或时间戳，统一成秒。"""
    if re.fullmatch(r"\d{9,}", s):
        return int(s)
    return int(time.mktime(time.strptime(s, "%Y-%m-%d")))


XHS_FEATURES = {
    "第一人称叙述": r"^(我|本人|记录|仅记录)|我(是|做|用|发现|试|练|终于|花)",
    "时间跨度或第N天": r"第\s*\d+\s*天|\d+\s*天|\d+\s*个?(月|周)|两个月|一个月|半年",
    "问句或求助": r"[？?]|怎么|如何|有没有|求|救命|SOS",
    "强情绪词": r"崩溃|绝望|社死|尴尬|焦虑|害怕|羞耻|丢脸|头皮发麻|汗流浃背|太像真人|气疯|心如死灰",
    "反常识或批评": r"不要|别再|别|千万|其实|真相|骗|智商税|不建议|为什么不",
    "清单或干货": r"\d+\s*(个|种|条|步|招|句)|合集|清单|攻略|方法|指南|教程",
    "AI 相关": r"AI|ai|GPT|Gemini|豆包|DeepSeek",
    "我做了产品": r"我做了|自己做|独立开发|开发了|做了个|上线",
}
THREADS_FEATURES = {
    "问句": r"[？?]|有沒有|有没有|推薦|推荐|求|what|how|anyone|\?",
    "第一人称": r"^(我|I )|我(自己|做|用|發現|发现)|I (made|built|use)|my ",
    "清单或数字": r"\d+\s*(個|个|種|种|條|条|本|款|tips|ways|things)|top \d+|\d+ (ways|tips|things)",
    "独立开发或产品": r"獨立開發|独立开发|我做了|做了一個|做了一个|app|App|工具|小工具|widget",
    "强情绪或共鸣": r"終於|终于|崩潰|崩溃|太|真的|爆|救命|怎麼現在才|怎么现在才|後悔|后悔",
}


def feature_table(rows, feats, text_key, metric):
    out = ["| 特征 | 含 条数 | 含 中位数 | 不含 中位数 | 倍数 |", "|---|---|---|---|---|"]
    for name, pat in feats.items():
        has = [r for r in rows if re.search(pat, r[text_key])]
        no = [r for r in rows if not re.search(pat, r[text_key])]
        if not has or not no:
            continue
        mh, mn = med([metric(r) for r in has]), med([metric(r) for r in no])
        flag = "" if len(has) >= 8 else "（样本少）"
        out.append(f"| {name}{flag} | {len(has)} | {mh} | {mn} | {mh / max(mn, 1):.1f} |")
    return "\n".join(out)


def xhs():
    rows = [r for r in dedupe(load("xhs.jsonl"), lambda r: (r["title"][:40], r["author"])) if r.get("likes") is not None]
    out = [f"# 小红书采样\n\n{len(rows)} 条，赞数中位数 {med([r['likes'] for r in rows])}，破千占 {sum(r['likes'] >= 1000 for r in rows) * 100 // max(len(rows), 1)}%。\n",
           "## 钩子特征（按赞数）\n", feature_table(rows, XHS_FEATURES, "title", lambda r: r["likes"])]
    vid = [r["likes"] for r in rows if r.get("video")]; img = [r["likes"] for r in rows if not r.get("video")]
    out.append(f"\n视频 {len(vid)} 条中位数 {med(vid)}，图文 {len(img)} 条中位数 {med(img)}。\n")
    out.append("## 各搜索词\n\n| 词 | 条数 | 中位数 | 最高 | 破千 |\n|---|---|---|---|---|")
    by = defaultdict(list)
    for r in rows:
        by[r.get("kw", "")].append(r["likes"])
    for kw, v in sorted(by.items(), key=lambda x: -med(x[1])):
        out.append(f"| {kw} | {len(v)} | {med(v)} | {max(v)} | {sum(x >= 1000 for x in v)} |")
    out.append("\n## 赞数前 30\n")
    for r in sorted(rows, key=lambda r: -r["likes"])[:30]:
        out.append(f"- {r['likes']} {'视频' if r.get('video') else '图文'} {r['title'][:46]} @{r['author']} {r.get('date', '')}（{r.get('kw', '')}）")
    related = defaultdict(int)
    for rec in A.load("keywords.jsonl"):
        if rec.get("platform") in (None, "xhs"):
            for w in rec.get("related") or []:
                related[w] += 1
    if related:
        out.append("\n## 平台给出的相关搜索词\n\n" + "、".join(w for w, _ in sorted(related.items(), key=lambda x: -x[1])[:40]))
    return out


def threads():
    # 同一条帖子会被相邻两屏各读一次，作者名还常常读空，按正文去重；界面提示行不是帖子。
    rows = [r for r in dedupe(load("threads.jsonl"), lambda r: (r.get("kw"), r["text"][:40]))
            if r["text"].strip() not in NOT_POSTS]
    if not rows:
        return ["# Threads 采样\n\n没有数据。\n"]
    likes = [r["likes"] for r in rows]
    shares = [r.get("shares") or 0 for r in rows]
    out = [f"# Threads 采样\n\n{len(rows)} 条，赞数中位数 {med(likes)}，分享中位数 {med(shares)}。\n"]
    big = [r for r in rows if r["likes"] >= 100]
    out.append(f"赞数 100 以上 {len(big)} 条，其中分享数高于回复数的 {sum((r.get('shares') or 0) > (r.get('replies') or 0) for r in big)} 条（分享多说明内容是拿来转给别人的）。\n")
    out.append("## 钩子特征（按赞数）\n")
    out.append(feature_table(rows, THREADS_FEATURES, "text", lambda r: r["likes"]))
    out.append("\n## 各搜索词\n\n| 词 | 条数 | 赞中位数 | 最高赞 | 100 赞以上 |\n|---|---|---|---|---|")
    by = defaultdict(list)
    for r in rows:
        by[r.get("kw", "")].append(r["likes"])
    for kw, v in sorted(by.items(), key=lambda x: -med(x[1])):
        out.append(f"| {kw} | {len(v)} | {med(v)} | {max(v)} | {sum(x >= 100 for x in v)} |")
    out.append("\n## 赞数前 30\n")
    for r in sorted(rows, key=lambda r: -r["likes"])[:30]:
        out.append(f"- {r['likes']} 赞 / {r.get('replies') or 0} 回 / {r.get('reposts') or 0} 转 / {r.get('shares') or 0} 分享 @{r.get('author', '')} {r.get('age', '')} {r['text'][:60]!r}（{r.get('kw', '')}）")
    return out


def instagram():
    # 作者名读空的记录留着，按正文去重，展示时写 -
    rows = [r for r in dedupe(load("instagram.jsonl"), lambda r: (r.get("kw"), r.get("author") or r["text"][:20], r["text"][:40]))
            if r.get("likes") is not None]
    if not rows:
        return ["# Instagram 采样\n\n没有数据。\n"]
    by = defaultdict(list)
    for r in rows:
        by[r.get("kw", "")].append(r["likes"])
    out = [f"# Instagram 采样\n\n{len(rows)} 条。\n", "## 各话题\n\n| 话题 | 条数 | 赞中位数 | 最高 |\n|---|---|---|---|"]
    for kw, v in sorted(by.items(), key=lambda x: -med(x[1])):
        out.append(f"| {kw} | {len(v)} | {med(v)} | {max(v)} |")
    out.append("\n## 赞数前 30\n")
    for r in sorted(rows, key=lambda r: -r["likes"])[:30]:
        out.append(f"- {r['likes']} 赞 / {r.get('comments') if r.get('comments') is not None else '-'} 评 / {r.get('reposts') if r.get('reposts') is not None else '-'} 转 @{r.get('author') or '-'} {r.get('kind', '')} {r['text'][:60]!r}（{r.get('kw', '')}）")
    return out


def accounts():
    seen = {}
    for r in load("profiles.jsonl"):
        if (r.get("name") or "").strip() in UI_LABELS:
            continue
        seen[(r.get("platform"), r.get("name"))] = r
    out = ["# 账号级研究\n", "| 平台 | 账号 | 粉丝 | 获赞与收藏 | 互动倍率 | 读到笔记 | 赞中位 | 最高 | 爆款依赖度 | 图文占比 |", "|---|---|---|---|---|---|---|---|---|---|"]
    bios = []
    for r in sorted(seen.values(), key=lambda r: r.get("followers") or 0):
        head = r.get("head") or []
        head_str = " ".join(head)
        raw_items = r.get("cards") if r.get("cards") is not None else (r.get("posts") or [])
        cards = [c for c in raw_items if c.get("likes") is not None]
        m = re.search(r"([\d.]+万?)获赞与收藏", head_str)
        total = A.parse_count(m.group(1)) if m else None
        if r.get("platform") == "xhs" and total is None and not cards:
            continue
        f = r.get("followers") or 0
        if not f:
            mf = re.search(r"([\d.]+万?)粉丝", head_str)
            f = A.parse_count(mf.group(1)) if mf else 0
        likes = sorted(c["likes"] for c in cards)
        mid = likes[len(likes) // 2] if likes else 0
        mx = likes[-1] if likes else 0
        img_col = f"{sum(1 for c in cards if not c.get('video')) * 100 // max(len(cards), 1)}%" if r.get("cards") is not None else "-"
        ratio = f"{total / f:.0f}" if total and f else "-"
        dep = f"{mx / max(mid, 1):.0f}" if likes else "-"
        out.append(f"| {r.get('platform')} | {r.get('name')} | {f} | {total or '-'} | {ratio} | {len(cards)} | {mid} | {mx} | {dep} | {img_col} |")
        head_bio = next((h for h in head if len(h) > 18 and not h.startswith(("笔记,", "视频,", "头像,", "小红书号", "图片,"))), "")
        bio = (r.get("bio") if r.get("platform") != "xhs" else "") or head_bio or (r.get("bio") or "")
        bios.append(f"- {r.get('name')}（{f} 粉）：{bio[:120]!r}")
    out.append("\n## 简介原文\n")
    out += bios
    return out


REPORTS = {"xhs": xhs, "threads": threads, "instagram": instagram, "accounts": accounts}


def main():
    global DATA_FILE, SINCE, UNTIL
    p = argparse.ArgumentParser(description="汇总 growth/data 下的采样，输出 markdown")
    p.add_argument("platform", choices=sorted(REPORTS))
    p.add_argument("--data", help="换一份数据集，写 growth/data 下的文件名，例如只算第一轮用 xhs.old.jsonl")
    p.add_argument("--since", type=arg_date, help="只要这个时间之后的记录，写 2026-12-09 或时间戳")
    p.add_argument("--until", type=arg_date, help="只要这个时间之前的记录")
    a = p.parse_args()
    DATA_FILE, SINCE, UNTIL = a.data, a.since, a.until
    print("\n".join(REPORTS[a.platform]()))


if __name__ == "__main__":
    main()
