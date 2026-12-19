#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# @name: 波多野结衣磁力爬虫（极速流水线·秒开版）
# @description: 纯自带库秒开；保留全部配图；3 个名字轮流搜 + 6帖子/12图片流水线 + 断点续爬 + 进度条
"""
按关键词（简体/繁体/日文）轮流爬 98堂 帖子里的磁力链接和全部配图。
保存方式：./output/<番号>/磁力链接.txt + 配图/
默认：首次运行全量抓取；再次运行自动读取状态文件，跳过已完成的帖子和已下载的配图。
"""
import html
import io
import json
import os
import queue
import re
import ssl
import sys
import threading
import time
import urllib.request
import zipfile
from concurrent.futures import ThreadPoolExecutor, wait
from urllib.parse import quote, urljoin

try:
    import bridge
except Exception:
    bridge = None

HERE = os.path.dirname(os.path.abspath(__file__))

UA = (
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
)

# ============== 可调参数 ==============
BASE = "https://djshh.u8qmd.work/"
OUT_ROOT = os.path.join(HERE, "output")
KEYWORDS = ["波多野结衣", "波多野結衣", "はたのゆい"]

POST_WORKERS = 6        # 同时抓几个帖子详情（建议 4~8）
IMG_WORKERS = 12        # 全局同时下载几张配图（建议 8~16）
SEARCH_DELAY = 1.2      # 搜索翻页间隔秒数（若频繁提示“刷新过于频繁”就调回 1.8~2.0）
MAX_IMAGES = 60         # 每帖最多保存配图数
DOWNLOAD_IMAGES = True  # 保留全部配图
# ======================================

STATE_FILE = os.path.join(OUT_ROOT, "crawl_hatano_state.json")
LOG_FILE = os.path.join(OUT_ROOT, "crawl_hatano.log")
STOP_FILE = os.path.join(HERE, "STOP_CRAWL")

CODE_RE = re.compile(
    r"(?<![A-Za-z0-9])(?:FC2[-\s]?PPV[-\s]?\d{6,8}|[A-Za-z]{2,15}-\d{2,6})(?![A-Za-z0-9])",
    re.I,
)
MAGNET_RE = re.compile(r"magnet:\?xt=urn:btih:[A-Za-z0-9]+(?:&[A-Za-z0-9=&%._-]+)*")

_LOG_LOCK = threading.Lock()
_STATE_LOCK = threading.Lock()
_STATS_LOCK = threading.Lock()
_SAFE_LOCK = threading.Lock()


def check_pause():
    if bridge and hasattr(bridge, "check_pause"):
        try:
            bridge.check_pause()
        except Exception:
            pass


def report_progress(percent, message):
    if bridge and hasattr(bridge, "report_progress"):
        try:
            pct = max(0, min(100, int(percent)))
            bridge.report_progress(pct, str(message))
        except Exception:
            pass


def log(*a):
    msg = time.strftime("[%m-%d %H:%M:%S] ") + " ".join(str(x) for x in a)
    with _LOG_LOCK:
        print(msg, flush=True)
        try:
            with open(LOG_FILE, "a", encoding="utf-8") as f:
                f.write(msg + "\n")
        except Exception:
            pass


class Crawler:
    def __init__(self, base, safe=None, outdir="/tmp/hatano_crawl", delay=1.2):
        self.base = base if base.endswith("/") else base + "/"
        self.safe = safe
        self.outdir = outdir
        self.delay = delay
        self.ctx = ssl.create_default_context()
        self.ctx.check_hostname = False
        self.ctx.verify_mode = ssl.CERT_NONE
        os.makedirs(outdir, exist_ok=True)

    def _get_safe(self):
        with _SAFE_LOCK:
            return self.safe

    def _set_safe(self, val):
        with _SAFE_LOCK:
            self.safe = val

    def fetch(self, url, binary=False, timeout=20):
        url = urljoin(self.base, url)
        for attempt in range(3):
            check_pause()
            headers = {
                "User-Agent": UA,
                "Accept-Language": "zh-CN,zh;q=0.9",
                "Referer": self.base,
            }
            safe = self._get_safe()
            if safe:
                headers["Cookie"] = f"_safe={safe}"
            req = urllib.request.Request(url, headers=headers)
            try:
                with urllib.request.urlopen(req, timeout=timeout, context=self.ctx) as r:
                    data = r.read()
                if binary:
                    return data
                text = data.decode("utf-8", "replace")
                if (
                    "safeid" in text
                    and len(text) < 4000
                    and url.rstrip("/") != self.base.rstrip("/")
                ):
                    m = re.search(r"safeid\s*=\s*['\"]([^'\"]+)['\"]", text)
                    if m:
                        self._set_safe(m.group(1))
                        continue
                return text
            except Exception as e:
                if attempt == 2:
                    log(f"[失败] {e} {url}")
                time.sleep(0.8 * (attempt + 1))
        return None

    @staticmethod
    def strip_tags(s):
        s = re.sub(r"<script.*?</script>", " ", s, flags=re.S | re.I)
        s = re.sub(r"<style.*?</style>", " ", s, flags=re.S | re.I)
        s = re.sub(r"<[^>]+>", " ", s)
        s = html.unescape(s)
        return re.sub(r"\s+", " ", s).strip()


def load_state():
    try:
        with open(STATE_FILE, encoding="utf-8") as f:
            j = json.load(f)
        return set(j.get("processed", [])), dict(j.get("codes", {}))
    except Exception:
        return set(), {}


def save_state(processed, codes):
    with _STATE_LOCK:
        tmp = STATE_FILE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(
                {"processed": sorted(processed), "codes": codes, "at": time.time()},
                f,
            )
        os.replace(tmp, STATE_FILE)


def safe_name(s):
    return re.sub(r'[\\/:*?"<>|]+', "_", s).strip() or "unknown"


def extract_code(title):
    m = CODE_RE.search(title or "")
    if not m:
        return None
    return re.sub(r"\s+", "", m.group(0)).upper()


def search_page(c, keyword, searchid=None, page=1):
    kw = quote(keyword)
    if searchid:
        url = (
            f"search.php?mod=forum&searchid={searchid}&orderby=lastpost"
            f"&ascdesc=desc&searchsubmit=yes&kw={kw}&page={page}&mobile=2"
        )
    else:
        url = f"search.php?mod=forum&srchtxt={kw}&searchsubmit=yes&mobile=2"

    text = None
    for attempt in range(4):
        check_pause()
        text = c.fetch(url)
        if text and "刷新过于频繁" in text:
            wait_s = 4 + attempt * 2
            log(f"[限频] {keyword} 第{page}页触发“刷新过于频繁”，等待 {wait_s}s 后重试")
            time.sleep(wait_s)
            continue
        break
    if not text:
        return None, None, []

    sid_m = re.search(r"searchid=([0-9a-f]+)", text)
    sid = sid_m.group(1) if sid_m else searchid

    items = []
    for href, _tid, raw in re.findall(
        r'<a[^>]+href="([^"]*viewthread[^"]*tid=(\d+)[^"]*)"[^>]*>(.*?)</a>',
        text,
        re.S,
    ):
        title = c.strip_tags(raw)
        if title and not title.isdigit():
            items.append((href.replace("&amp;", "&"), title))

    total = None
    m = re.search(r"相关内容\s*([\d,]+)\s*个", c.strip_tags(text))
    if m:
        total = int(m.group(1).replace(",", ""))
    return sid, total, items


def extract_from_attachments(c, text, limit=6):
    mags = set()
    links = [html.unescape(x) for x in re.findall(r'href="([^"]*mod=attachment[^"]*)"', text)]
    for u in links[:limit]:
        data = c.fetch(u, binary=True)
        if not data:
            continue
        if data[:2] == b"PK":
            try:
                zf = zipfile.ZipFile(io.BytesIO(data))
                for name in zf.namelist()[:20]:
                    if name.endswith((".txt", ".md", ".nfo", ".url", ".html", ".htm")):
                        s = zf.read(name).decode("utf-8", "replace")
                        mags.update(MAGNET_RE.findall(s))
            except Exception:
                pass
        else:
            s = data.decode("utf-8", "replace")
            mags.update(MAGNET_RE.findall(s))
    return list(mags)


def download_one_image(c, url, path):
    if os.path.exists(path) and os.path.getsize(path) > 0:
        return False
    data = c.fetch(url, binary=True, timeout=25)
    if data:
        tmp = path + ".part"
        with open(tmp, "wb") as fh:
            fh.write(data)
        os.replace(tmp, path)
        return True
    return False


def save_post(title, tid, magnets, images, c, codes, img_pool):
    code = extract_code(title) or f"tid_{tid}"
    with _STATE_LOCK:
        folder = os.path.join(OUT_ROOT, safe_name(code))
        if code in codes and codes[code] != tid:
            folder = os.path.join(OUT_ROOT, f"{safe_name(code)}_{tid}")
        codes[code] = tid

    os.makedirs(folder, exist_ok=True)

    p = os.path.join(folder, "磁力链接.txt")
    old = set()
    if os.path.exists(p):
        with open(p, encoding="utf-8") as f:
            old = set(x.strip() for x in f if x.strip())
    new = [m for m in magnets if m not in old]
    if new:
        with open(p, "a", encoding="utf-8") as f:
            f.write("\n".join(new) + "\n")

    img_saved = 0
    if DOWNLOAD_IMAGES and images:
        img_dir = os.path.join(folder, "配图")
        os.makedirs(img_dir, exist_ok=True)
        futures = []
        for n, u in enumerate(images[:MAX_IMAGES], 1):
            ext = os.path.splitext(u.split("?")[0])[1].lower()
            if ext not in (".jpg", ".jpeg", ".png", ".gif", ".webp"):
                ext = ".jpg"
            img_path = os.path.join(img_dir, f"{n}{ext}")
            if os.path.exists(img_path) and os.path.getsize(img_path) > 0:
                continue
            futures.append(img_pool.submit(download_one_image, c, u, img_path))
        if futures:
            wait(futures)
            for fut in futures:
                try:
                    if fut.result():
                        img_saved += 1
                except Exception:
                    pass

    return folder, img_saved


def process_tid(c, tid, title, codes, img_pool):
    check_pause()
    text = c.fetch(f"forum.php?mod=viewthread&tid={tid}&mobile=2")
    if not text:
        log(f"  [{tid}] 详情页抓取失败")
        return False, 0, 0

    m = re.search(r"<title>(.*?)</title>", text, re.S)
    page_title = c.strip_tags(m.group(1)).split(" - ")[0] if m else ""
    if page_title and title not in page_title:
        title = page_title

    magnets = list(dict.fromkeys(MAGNET_RE.findall(text)))
    if not magnets:
        magnets = extract_from_attachments(c, text)
    if not magnets:
        return True, 0, 0

    images = []
    for src in re.findall(r'<img[^>]+src="([^"]+)"[^>]*>', text):
        full = urljoin(c.base, src)
        if any(k in full for k in ("tupian", "attach", "/forum/", "postimg")):
            if full not in images:
                images.append(full)

    folder, img_saved = save_post(title or page_title, tid, magnets, images, c, codes, img_pool)
    log(f"  [{tid}] 磁力 {len(magnets)} 条 | 新配图 {img_saved}/{len(images[:MAX_IMAGES])} 张 -> {folder}")
    return True, len(magnets), img_saved


def main_once(full=False):
    c = Crawler(BASE, outdir="/tmp/hatano_crawl", delay=SEARCH_DELAY)
    processed, codes = load_state()
    log(f"[断点] 已读取历史进度：{len(processed)} 帖")

    task_q = queue.Queue()
    queued_tids = set(processed)
    search_done = threading.Event()

    stats = {
        "pages_done": 0,
        "pages_total": len(KEYWORDS),
        "queued": 0,
        "done_posts": 0,
        "saved_posts": 0,
        "saved_magnets": 0,
        "saved_images": 0,
        "last_save": time.time(),
    }

    def update_progress():
        with _STATS_LOCK:
            pd = stats["pages_done"]
            pt = max(stats["pages_total"], pd, 1)
            q_raw = stats["queued"]
            q_total = max(q_raw, 1)
            dp = stats["done_posts"]
            sp = stats["saved_posts"]
            sm = stats["saved_magnets"]
            si = stats["saved_images"]
        search_ratio = pd / pt
        post_ratio = (dp / q_total) if q_raw > 0 else (1.0 if search_done.is_set() else 0.0)
        pct = int((search_ratio * 0.2 + post_ratio * 0.8) * 100)
        if search_done.is_set() and dp >= q_raw:
            pct = 100
        elif pct >= 100:
            pct = 99
        msg = f"搜页 {pd}/{pt} | 帖子 {dp}/{q_raw} | 已存 {sp}帖 {sm}磁力 {si}图"
        report_progress(pct, msg)

    def post_worker(img_pool):
        while True:
            item = task_q.get()
            if item is None:
                task_q.task_done()
                break
            tid, title = item
            try:
                if os.path.exists(STOP_FILE):
                    continue
                ok, n_mag, n_img = process_tid(c, tid, title, codes, img_pool)
                if ok:
                    with _STATE_LOCK:
                        processed.add(tid)
                    with _STATS_LOCK:
                        stats["done_posts"] += 1
                        if n_mag > 0:
                            stats["saved_posts"] += 1
                            stats["saved_magnets"] += n_mag
                        stats["saved_images"] += n_img
                        need_save = (time.time() - stats["last_save"]) >= 2.0 or stats["done_posts"] == stats["queued"]
                        if need_save:
                            stats["last_save"] = time.time()
                    if need_save:
                        save_state(processed, codes)
                else:
                    with _STATS_LOCK:
                        stats["done_posts"] += 1
            except Exception as e:
                log(f"  [{tid}] 异常: {e}")
                with _STATS_LOCK:
                    stats["done_posts"] += 1
            finally:
                update_progress()
                task_q.task_done()

    img_pool = ThreadPoolExecutor(max_workers=IMG_WORKERS)
    workers = []
    for _ in range(POST_WORKERS):
        t = threading.Thread(target=post_worker, args=(img_pool,), daemon=True)
        t.start()
        workers.append(t)

    kw_states = [
        {"kw": kw, "sid": None, "page": 1, "max_page": 1, "got_total": False, "done": False}
        for kw in KEYWORDS
    ]
    report_progress(0, "开始轮流搜索 3 个关键词...")

    try:
        while any(not s["done"] for s in kw_states):
            if os.path.exists(STOP_FILE):
                log("[停止] 发现 STOP_CRAWL，停止翻页")
                break
            for s in kw_states:
                if s["done"]:
                    continue
                if os.path.exists(STOP_FILE):
                    break
                check_pause()
                kw = s["kw"]
                page = s["page"]
                sid, total, items = search_page(c, kw, s["sid"], page)

                if not items:
                    log(f"[搜索] {kw}: 第{page}页无结果/结束")
                    s["done"] = True
                    continue

                if not s["got_total"]:
                    s["got_total"] = True
                    s["max_page"] = max(1, (total + 19) // 20) if total else 1
                    with _STATS_LOCK:
                        stats["pages_total"] += max(0, s["max_page"] - 1)
                    log(f"[搜索] {kw}: 共 {total} 个结果（约 {s['max_page']} 页），第1页 {len(items)} 条")
                else:
                    log(f"[搜索] {kw}: 第{page}/{s['max_page']}页 {len(items)} 条")

                if sid:
                    s["sid"] = sid

                page_tids = []
                for href, title in items:
                    m = re.search(r"tid=(\d+)", href)
                    if not m:
                        continue
                    tid = m.group(1)
                    page_tids.append(tid)
                    if tid not in queued_tids:
                        queued_tids.add(tid)
                        task_q.put((tid, title))
                        with _STATS_LOCK:
                            stats["queued"] += 1

                with _STATS_LOCK:
                    stats["pages_done"] += 1
                update_progress()

                if not full and page_tids and all(t in processed for t in page_tids):
                    log(f"[搜索] {kw}: 第{page}页全部已处理，停止该关键词翻页")
                    s["done"] = True
                    continue

                if page >= s["max_page"] or not s["sid"]:
                    s["done"] = True
                    continue

                s["page"] += 1
                time.sleep(SEARCH_DELAY)
    finally:
        search_done.set()
        log("[搜索完毕] 等待后台队列中的帖子与配图全部下载完成...")
        for _ in workers:
            task_q.put(None)
        for t in workers:
            t.join()
        img_pool.shutdown(wait=True)
        save_state(processed, codes)
        update_progress()

    log(
        f"[完成] 本轮新存 {stats['saved_posts']} 帖 | "
        f"磁力 {stats['saved_magnets']} 条 | 新配图 {stats['saved_images']} 张 | "
        f"累计已处理 {len(processed)} 帖"
    )
    return stats["saved_posts"], stats["queued"]


def main():
    full = "--full" in sys.argv
    os.makedirs(OUT_ROOT, exist_ok=True)
    log(
        f"=== 波多野结衣 磁力爬虫启动（{'全量' if full else '增量补新帖'} | "
        f"秒开轮流搜3词 | {POST_WORKERS}帖/{IMG_WORKERS}图 流水线） ==="
    )
    main_once(full=full)
    log("=== 本次运行结束 ===")


if __name__ == "__main__":
    main()
