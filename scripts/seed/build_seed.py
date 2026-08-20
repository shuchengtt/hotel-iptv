#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate a seed SQL file that inserts categorized IPTV channels into the
current IPTV system (draft_channels) using real, maintained public sources.

Sources: iptv-org community playlists (cn/hk/tw/us/jp).
Output : scripts/seed/seed.sql  (+ prints a category summary)
"""
import json
import os
import re
import uuid

BASE = os.path.dirname(os.path.abspath(__file__))
FILES = {
    "cn": os.path.join(BASE, "cn.m3u"),
    "hk": os.path.join(BASE, "hk.m3u"),
    "tw": os.path.join(BASE, "tw.m3u"),
    "us": os.path.join(BASE, "us.m3u"),
    "jp": os.path.join(BASE, "jp.m3u"),
}

QUALITY_RE = [
    (re.compile(r"\(1080p\)"), "FHD"),
    (re.compile(r"@HD", re.I), "FHD"),
    (re.compile(r"\(720p\)"), "HD"),
    (re.compile(r"@SD", re.I), "HD"),
    (re.compile(r"\(576p\)|\(480p\)"), "SD"),
]
BLOCKED_RE = re.compile(r"\[Geo-blocked\]|\[Not 24/7\]", re.I)
STRIP_RE = re.compile(r"\((1080p|720p|576p|480p)\)|\[[^\]]*\]|\([0-9]+p\)", re.I)
QUAL_RANK = {"FHD": 3, "HD": 2, "SD": 1}


def parse_m3u(path):
    out = []
    if not os.path.exists(path):
        return out
    with open(path, encoding="utf-8", errors="replace") as f:
        lines = f.read().splitlines()
    cur = None
    for line in lines:
        line = line.strip()
        if line.startswith("#EXTINF"):
            tid = ""
            m = re.search(r'tvg-id="([^"]*)"', line)
            if m:
                tid = m.group(1)
            name = line.split(",", 1)[1] if "," in line else ""
            cur = {"tvg_id": tid, "name": name, "url": "", "file": os.path.basename(path)}
        elif line.startswith(("http://", "https://", "rtsp://")):
            if cur is not None:
                cur["url"] = line
                out.append(cur)
                cur = None
    return out


def quality_of(e):
    for rx, q in QUALITY_RE:
        if rx.search(e["name"] + " " + e["tvg_id"]):
            return q
    return "SD"


def blocked_of(e):
    return bool(BLOCKED_RE.search(e["name"]))


def clean_name(name):
    n = STRIP_RE.sub("", name)
    n = re.sub(r"\s+", " ", n).strip()
    return n


def source_type_of(url):
    if ".m3u8" in url:
        return "hls"
    if url.startswith("rtsp://"):
        return "rtsp"
    return "http_stream"


def ascii_slug(name):
    toks = re.findall(r"[A-Za-z0-9]+", name)
    s = "-".join(toks).lower()
    return s or "ch"


CCTV_TARGETS = [
    ("cctv1", "CCTV-1 综合", "综合与新闻", r"CCTV[- ]?1(?![\dk])", 1, True),
    ("cctv2", "CCTV-2 财经", "专业频道", r"CCTV[- ]?2(?![\dk])", 2, True),
    ("cctv3", "CCTV-3 综艺", "专业频道", r"CCTV[- ]?3(?![\dk])", 3, False),
    ("cctv4", "CCTV-4 中文国际", "综合与新闻", r"CCTV[- ]?4(?![\dK])", 4, True),
    ("cctv5", "CCTV-5 体育", "专业频道", r"CCTV[- ]?5(?![\d+Kk])", 5, True),
    ("cctv5plus", "CCTV-5+ 体育赛事", "专业频道", r"CCTV[- ]?5\+", 6, True),
    ("cctv6", "CCTV-6 电影", "专业频道", r"CCTV[- ]?6(?![\dk])", 7, True),
    ("cctv8", "CCTV-8 电视剧", "专业频道", r"CCTV[- ]?8(?![\dKk])", 8, True),
    ("cctv7", "CCTV-7 国防军事", "专业频道", r"CCTV[- ]?7(?![\dk])", 9, False),
    ("cctv9", "CCTV-9 纪录片", "专业频道", r"CCTV[- ]?9(?![\dk])", 10, False),
    ("cctv10", "CCTV-10 科教", "专业频道", r"CCTV[- ]?10\b", 11, False),
    ("cctv11", "CCTV-11 戏曲", "专业频道", r"CCTV[- ]?11\b", 12, False),
    ("cctv13", "CCTV-13 新闻", "综合与新闻", r"CCTV[- ]?13\b", 13, True),
    ("cctv12", "CCTV-12 社会与法", "专业频道", r"CCTV[- ]?12\b", 14, False),
    ("cctv14", "CCTV-14 少儿", "专业频道", r"CCTV[- ]?14\b", 15, False),
    ("cctv15", "CCTV-15 音乐", "专业频道", r"CCTV[- ]?15\b", 16, False),
    ("cctv17", "CCTV-17 农业农村", "专业频道", r"CCTV[- ]?17\b", 17, False),
    ("cctv4k", "CCTV-4K 超高清", "超高清与数字频道", r"CCTV[- ]?4K", 18, False),
    ("cctv8k", "CCTV-8K 超高清", "超高清与数字频道", r"CCTV[- ]?8K", 19, False),
    ("fyfootball", "风云足球", "超高清与数字频道", r"风云足球", 20, False),
    ("bqkj", "兵器科技", "超高清与数字频道", r"兵器科技", 21, False),
    ("dyjc", "第一剧场", "超高清与数字频道", r"第一剧场", 22, False),
]

HOT = {"湖南", "浙江", "江苏", "东方", "北京", "广东"}
SAT_RE = re.compile(r"([\u4e00-\u9fff]+卫视)")
PRO_RULES = [
    (re.compile(r"体育|足球|篮球|赛事|网球|高尔夫|五星体育|咪咕体育|欧洲足球"), ("专业轮播与专题频道", "体育赛事")),
    (re.compile(r"卡通|少儿|动漫|动画|亲子|金鹰|卡酷|炫动"), ("专业轮播与专题频道", "少儿动漫")),
    (re.compile(r"电竞|游戏|电子竞技|GTV"), ("专业轮播与专题频道", "电竞与游戏")),
    (re.compile(r"影视|电影|剧场|院线|动作电影|经典剧场|影迷|4K影视"), ("专业轮播与专题频道", "影视轮播")),
]
DIALECT_RE = re.compile(r"粤|珠江|南方卫视|闽南|潮汕|客家|方言")

INTL_TARGETS = [
    ("nhkworld", "NHK World-Japan", r"NHK World"),
    ("natgeo", "National Geographic", r"National Geographic(?! Latin| Wild)"),
    ("natgeowild", "National Geographic Wild", r"National Geographic Wild"),
    ("france24", "France 24", r"France 24"),
    ("dw", "Deutsche Welle", r"Deutsche Welle"),
    ("aljazeera", "Al Jazeera", r"Al Jazeera"),
    ("cgtn", "CGTN", r"CGTN"),
]

# Manual fallback candidates for channels absent from iptv-org (unverified, web-sourced).
MANUAL = {
    "cctv5": {
        "url": "http://111.63.117.13:6060/030000001000/CCTV-5/CCTV-5.m3u8",
        "note": "manual_candidate_unverified (web-sourced, likely ISP-internal)",
    },
}

# Missing major satellites (copyright-removed from iptv-org) — China Mobile IPTV candidates.
SAT_MANUAL = {
    "湖南卫视": "http://charging-rh.ha.chinamobile.com/gitv_live/G_HUNAN-HD-265-5M/G_HUNAN-HD-265-5M.m3u8",
    "东方卫视": "http://charging-rh.ha.chinamobile.com/gitv_live/G_DONGFANG-HD-265-5M/G_DONGFANG-HD-265-5M.m3u8",
    "广东卫视": "http://charging-rh.ha.chinamobile.com/gitv_live/G_GUANGDONG-HD-265-5M/G_GUANGDONG-HD-265-5M.m3u8",
    "湖北卫视": "http://charging-rh.ha.chinamobile.com/gitv_live/G_HUBEI-HD-265-5M/G_HUBEI-HD-265-5M.m3u8",
}

RADIO_RE = re.compile(r"广播|电台|Radio|FM |频率|之声")


def best(entries):
    if not entries:
        return None
    def score(e):
        return (0 if blocked_of(e) else 1, QUAL_RANK[quality_of(e)], 1 if source_type_of(e["url"]) == "hls" else 0)
    return sorted(entries, key=score, reverse=True)[0]


def main():
    all_entries = []
    for p in FILES.values():
        all_entries.extend(parse_m3u(p))

    # dedupe by cleaned name, keep best
    by_name = {}
    for e in all_entries:
        if not e["url"]:
            continue
        cn = clean_name(e["name"])
        key = cn.lower()
        if key not in by_name:
            by_name[key] = []
        by_name[key].append(e)
    dedup = {k: best(v) for k, v in by_name.items()}

    def find(pred):
        hits = []
        for k, e in dedup.items():
            if pred(e):
                hits.append(e)
        return best(hits)

    # existing slugs (8 placeholder CCTV channels)
    existing = {"cctv1", "cctv2", "cctv4", "cctv5", "cctv5plus", "cctv6", "cctv8", "cctv13"}
    used_numbers = {1, 2, 4, 5, 6, 7, 8, 13}

    def assign(base):
        n = base
        while n in used_numbers:
            n += 1
        used_numbers.add(n)
        return n

    rows = []  # (number, name, slug, category, subcategory, source_type, url, quality, metadata)

    # --- CCTV ---
    for slug, name, sub, pat, pref, exists in CCTV_TARGETS:
        e = find(lambda x: re.search(pat, x["name"], re.I))
        if e is None and slug in MANUAL:
            m = MANUAL[slug]
            e = {"tvg_id": "manual", "name": name, "url": m["url"], "file": "manual"}
        if e is None:
            continue
        num = pref if exists else assign(pref)
        meta = {"tvg_id": e["tvg_id"], "blocked": blocked_of(e), "origin": "iptv-org/cn"}
        if slug in MANUAL:
            meta["note"] = MANUAL[slug]["note"]
        rows.append((num, name, slug, "央视频道", sub, source_type_of(e["url"]),
                     e["url"], quality_of(e), meta))

    # --- Satellite (卫视) from cn ---
    sat_entries = [e for e in dedup.values() if "卫视" in e["name"]]
    # hot first
    hot_list, prov_list = [], []
    for e in sat_entries:
        m = SAT_RE.search(e["name"])
        sat_name = m.group(1) if m else clean_name(e["name"])
        is_hot = any(h in e["name"] for h in HOT)
        sub = "热门卫视" if is_hot else "地方省台"
        num = assign(100) if is_hot else assign(106)
        target = (num, sat_name, ascii_slug(sat_name) + "-" + str(num),
                  "卫视频道", sub, source_type_of(e["url"]), e["url"], quality_of(e),
                  {"tvg_id": e["tvg_id"], "blocked": blocked_of(e), "origin": "iptv-org/cn"})
        (hot_list if is_hot else prov_list).append(target)
    rows.extend(hot_list)
    rows.extend(prov_list)

    # Missing major satellites (manual China-Mobile IPTV candidates, unverified)
    existing_sat = {sat_name for (_, sat_name, *_rest) in hot_list + prov_list}
    for nm, url in SAT_MANUAL.items():
        if nm in existing_sat:
            continue
        num = assign(100)
        rows.append((num, nm, ascii_slug(nm) + "-" + str(num), "卫视频道", "热门卫视",
                     "hls", url, "HD",
                     {"note": "manual_candidate_unverified (China Mobile IPTV)", "origin": "web"}))

    # --- HK / TW ---
    for f, sub, base in [("hk.m3u", "港澳频道", 200), ("tw.m3u", "台湾频道", 230)]:
        for e in dedup.values():
            if e.get("file") != f:
                continue
            nm = clean_name(e["name"])
            num = assign(base)
            rows.append((num, nm, ascii_slug(nm) + "-" + str(num),
                         "港澳台及国际频道", sub, source_type_of(e["url"]), e["url"],
                         quality_of(e), {"tvg_id": e["tvg_id"], "blocked": blocked_of(e), "origin": "iptv-org/" + f[:2]}))

    # --- International ---
    for slug, name, pat in INTL_TARGETS:
        e = find(lambda x: re.search(pat, x["name"], re.I))
        if e is None:
            continue
        rows.append((assign(300), name, slug, "港澳台及国际频道", "国际新闻/综合",
                     source_type_of(e["url"]), e["url"], quality_of(e),
                     {"tvg_id": e["tvg_id"], "blocked": blocked_of(e), "origin": "iptv-org"}))

    # --- Local ground / dialect / professional (cn, non-CCTV non-卫视) ---
    for e in dedup.values():
        if e.get("file") != "cn.m3u":
            continue
        if "CCTV" in e["name"] or "卫视" in e["name"]:
            continue
        if RADIO_RE.search(e["name"]):
            continue  # skip radio stations, keep TV channels only
        nm = clean_name(e["name"])
        cat, sub = "卫视频道", "地方地面频道"
        for rx, (c, s) in PRO_RULES:
            if rx.search(e["name"]):
                cat, sub = c, s
                break
        else:
            if DIALECT_RE.search(e["name"]):
                cat, sub = "卫视频道", "地方特色与方言"
        num = assign(400)
        rows.append((num, nm, ascii_slug(nm) + "-" + str(num), cat, sub,
                     source_type_of(e["url"]), e["url"], quality_of(e),
                     {"tvg_id": e["tvg_id"], "blocked": blocked_of(e), "origin": "iptv-org/cn"}))

    # --- emit SQL ---
    sql = []
    sql.append("-- Auto-generated seed: categorized IPTV channels from iptv-org public playlists")
    sql.append("-- Add classification columns (idempotent)")
    sql.append("ALTER TABLE draft_channels ADD COLUMN IF NOT EXISTS category varchar(64) NOT NULL DEFAULT '未分类';")
    sql.append("ALTER TABLE draft_channels ADD COLUMN IF NOT EXISTS subcategory varchar(64);")
    sql.append("ALTER TABLE draft_channels ADD COLUMN IF NOT EXISTS quality varchar(8);")
    sql.append("ALTER TABLE draft_channels ADD COLUMN IF NOT EXISTS metadata jsonb NOT NULL DEFAULT '{}'::jsonb;")
    sql.append("")

    # UPDATE existing 8 placeholder CCTV channels
    for num, name, slug, cat, sub, stype, url, qual, meta in rows:
        if slug in existing:
            sql.append(
                "UPDATE draft_channels SET source_url={u}, source_type={st}, category={c}, "
                "subcategory={sc}, quality={q}, metadata={m}, enabled=false, updated_at=now() "
                "WHERE slug={sl};".format(
                    u=sqlv(url), st=sqlv(stype), c=sqlv(cat), sc=sqlv(sub),
                    q=sqlv(qual), m=sqlv(json.dumps(meta, ensure_ascii=False)), sl=sqlv(slug)))
    # INSERT new channels
    for num, name, slug, cat, sub, stype, url, qual, meta in rows:
        if slug in existing:
            continue
        cid = str(uuid.uuid4())
        mp = "/live/" + slug
        sql.append(
            "INSERT INTO draft_channels (id, number, name, slug, sort_order, enabled, "
            "source_type, source_url, source_username, source_password_encrypted, "
            "source_headers_encrypted, media_path, category, subcategory, quality, metadata) "
            "VALUES ({id}, {num}, {nm}, {sl}, {so}, false, {st}, {u}, NULL, NULL, '{{}}'::jsonb, {mp}, {c}, {sc}, {q}, {m});".format(
                id=sqlv(cid), num=num, nm=sqlv(name), sl=sqlv(slug), so=num,
                st=sqlv(stype), u=sqlv(url), mp=sqlv(mp), c=sqlv(cat), sc=sqlv(sub),
                q=sqlv(qual), m=sqlv(json.dumps(meta, ensure_ascii=False))))

    out_path = os.path.join(BASE, "seed.sql")
    with open(out_path, "w", encoding="utf-8") as f:
        f.write("\n".join(sql) + "\n")

    # summary
    from collections import Counter
    cat_counter = Counter((r[3], r[4]) for r in rows)
    print("Total channels prepared:", len(rows))
    print("Existing CCTV updated:", sum(1 for r in rows if r[2] in existing))
    print("New inserted:", sum(1 for r in rows if r[2] not in existing))
    print("By category:")
    for (c, s), n in sorted(cat_counter.items()):
        print(f"  {c} / {s}: {n}")
    print("Seed SQL written to:", out_path)


def sqlv(v):
    if v is None:
        return "NULL"
    s = str(v).replace("'", "''")
    return "'" + s + "'"


if __name__ == "__main__":
    main()
