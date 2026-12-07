#!/usr/bin/env python3

import argparse
import concurrent.futures
import hashlib
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import time
from pathlib import Path


VIDEO_EXTENSIONS = {".mp4", ".mkv", ".avi", ".mov", ".webm", ".m4v", ".3gp", ".ts"}
SUBTITLE_EXTENSIONS = {".srt", ".vtt", ".ass", ".ssa", ".ttml"}
INDEX_FILE_NAME = ".yycartoon-index.db"
POSTER_DIRECTORY_NAME = ".yycartoon-posters"
SCHEMA_VERSION = 4


def parse_args():
    parser = argparse.ArgumentParser(
        description="Scan a cartoon drive, generate TV-ready posters and a SQLite index."
    )
    parser.add_argument("root", type=Path, help="Cartoon library root directory")
    parser.add_argument("--tree-uri", default="", help="Optional Android tree URI stored in metadata")
    parser.add_argument("--ffmpeg", default="ffmpeg", help="ffmpeg executable path")
    parser.add_argument("--ffprobe", default="ffprobe", help="ffprobe executable path")
    parser.add_argument("--poster-width", type=int, default=480, help="Poster width in pixels")
    parser.add_argument("--poster-height", type=int, default=270, help="Poster height in pixels")
    parser.add_argument("--workers", type=int, default=4, help="Parallel poster extraction jobs")
    parser.add_argument("--no-posters", action="store_true", help="Generate only the SQLite index")
    parser.add_argument("--overwrite-posters", action="store_true", help="Regenerate existing posters")
    parser.add_argument("--clean-posters", action="store_true", help="Delete unused posters before indexing")
    return parser.parse_args()


def require_command(command, install_hint):
    if shutil.which(command) is None:
        raise SystemExit(f"未找到 {command}。请先安装：{install_hint}")


def natural_key(value):
    parts = re.split(r"(\d+)", value)
    return tuple((0, int(part)) if part.isdigit() else (1, part.lower()) for part in parts)


def relative_posix(path, root):
    return path.relative_to(root).as_posix()


def stable_name(path):
    return hashlib.sha256(path.as_posix().encode("utf-8")).hexdigest()


def subtitle_base_name(path):
    name = path.stem.lower()
    for suffix in (".zh-cn", ".zh-hans", ".zh-hant", ".zh-tw", ".zh", ".chs", ".cht", ".chi", ".cn"):
        if name.endswith(suffix):
            name = name[: -len(suffix)]
            break
    return name


def scan_library(root):
    subtitles = {}
    videos = []
    for directory, subdirectories, filenames in os.walk(root):
        subdirectories[:] = [name for name in subdirectories if not name.startswith(".")]
        for filename in filenames:
            if filename.startswith("."):
                continue
            path = Path(directory) / filename
            if not path.is_file():
                continue
            extension = path.suffix.lower()
            if extension in VIDEO_EXTENSIONS:
                videos.append(path)
            elif extension in SUBTITLE_EXTENSIONS:
                key = (path.parent.relative_to(root).as_posix().lower(), subtitle_base_name(path))
                subtitles[key] = path

    videos.sort(key=lambda path: natural_key(path.relative_to(root).as_posix()))
    records = []
    for path in videos:
        relative = path.relative_to(root)
        parts = relative.parts
        if len(parts) >= 3:
            show_name = parts[0]
            season = parts[1]
        elif len(parts) == 2:
            show_name = parts[0]
            season = "第1季"
        else:
            show_name = "未分组动画"
            season = "第1季"
        subtitle = subtitles.get((path.parent.relative_to(root).as_posix().lower(), path.stem.lower()))
        records.append(
            {
                "path": path,
                "relative": relative.as_posix(),
                "show_name": show_name,
                "season": season,
                "display_name": path.stem,
                "subtitle_relative": relative_posix(subtitle, root) if subtitle else None,
            }
        )
    return records


def probe_duration(path, ffprobe):
    result = subprocess.run(
        [ffprobe, "-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", str(path)],
        capture_output=True,
        text=True,
    )
    try:
        return float(result.stdout.strip())
    except ValueError:
        return 0.0


def extract_poster(record, poster_path, args):
    if poster_path.exists() and not args.overwrite_posters:
        return True
    poster_path.parent.mkdir(parents=True, exist_ok=True)
    temporary_path = poster_path.with_suffix(".tmp.jpg")
    duration = probe_duration(record["path"], args.ffprobe)
    seek_time = min(max(duration * 0.25, 1.0), 300.0) if duration > 2.0 else 0.0
    scale = (
        f"thumbnail=30,scale={args.poster_width}:{args.poster_height}:"
        "force_original_aspect_ratio=increase,crop="
        f"{args.poster_width}:{args.poster_height}"
    )
    base_command = [args.ffmpeg, "-hide_banner", "-loglevel", "error", "-y"]
    attempts = []
    if seek_time > 0:
        attempts.append(["-ss", f"{seek_time:.3f}", "-i", str(record["path"])])
    attempts.append(["-i", str(record["path"])])
    for input_arguments in attempts:
        command = base_command + input_arguments + ["-vf", scale, "-frames:v", "1", "-q:v", "4", str(temporary_path)]
        result = subprocess.run(command, capture_output=True, text=True)
        if result.returncode == 0 and temporary_path.exists() and temporary_path.stat().st_size > 0:
            temporary_path.replace(poster_path)
            return True
        temporary_path.unlink(missing_ok=True)
    return False


def clean_posters(root, valid_names):
    poster_directory = root / POSTER_DIRECTORY_NAME
    if not poster_directory.exists():
        return 0
    removed = 0
    for path in poster_directory.glob("*.jpg"):
        if path.stem not in valid_names:
            path.unlink(missing_ok=True)
            removed += 1
    return removed


def write_index(root, records, poster_paths, tree_uri):
    database_path = root / INDEX_FILE_NAME
    temporary_path = root / f"{INDEX_FILE_NAME}.tmp"
    temporary_path.unlink(missing_ok=True)
    with sqlite3.connect(temporary_path) as connection:
        connection.executescript(
            """
            PRAGMA journal_mode=DELETE;
            CREATE TABLE videos (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                show_name TEXT NOT NULL,
                season TEXT NOT NULL,
                relative_path TEXT NOT NULL UNIQUE,
                display_name TEXT NOT NULL,
                uri TEXT NOT NULL,
                subtitle_uri TEXT,
                poster_path TEXT
            );
            CREATE INDEX index_videos_show_season ON videos(show_name, season);
            CREATE TABLE metadata (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                schema_version INTEGER NOT NULL,
                tree_uri TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            );
            """
        )
        rows = []
        for record in records:
            poster_path = poster_paths.get(record["relative"])
            rows.append(
                (
                    record["show_name"],
                    record["season"],
                    record["relative"],
                    record["display_name"],
                    record["relative"],
                    record["subtitle_relative"],
                    poster_path,
                )
            )
        connection.executemany(
            "INSERT INTO videos(show_name, season, relative_path, display_name, uri, subtitle_uri, poster_path) VALUES(?, ?, ?, ?, ?, ?, ?)",
            rows,
        )
        connection.execute(
            "INSERT INTO metadata(id, schema_version, tree_uri, updated_at) VALUES(1, ?, ?, ?)",
            (SCHEMA_VERSION, tree_uri, int(time.time() * 1000)),
        )
        connection.execute(f"PRAGMA user_version={SCHEMA_VERSION}")
        connection.commit()
        connection.execute("VACUUM")
    temporary_path.replace(database_path)
    return database_path


def main():
    args = parse_args()
    root = args.root.expanduser().resolve()
    if not root.is_dir():
        raise SystemExit(f"目录不存在：{root}")
    if not args.no_posters:
        require_command(args.ffmpeg, "macOS 可用 brew install ffmpeg")
        require_command(args.ffprobe, "macOS 可用 brew install ffmpeg")

    records = scan_library(root)
    if not records:
        raise SystemExit(f"没有找到视频，请确认目录结构：{root}")

    poster_directory = root / POSTER_DIRECTORY_NAME
    poster_paths = {}
    poster_names = set()
    for record in records:
        poster_name = stable_name(Path(record["relative"]))
        poster_names.add(poster_name)
        poster_paths[record["relative"]] = f"{POSTER_DIRECTORY_NAME}/{poster_name}.jpg"

    if args.clean_posters:
        removed = clean_posters(root, poster_names)
        print(f"清理无用海报：{removed} 张")

    failed = []
    if args.no_posters:
        poster_paths.clear()
        print("跳过海报生成")
    else:
        poster_directory.mkdir(parents=True, exist_ok=True)
        worker_count = max(1, args.workers)
        with concurrent.futures.ThreadPoolExecutor(max_workers=worker_count) as executor:
            futures = {}
            for record in records:
                poster_path = root / poster_paths[record["relative"]]
                future = executor.submit(extract_poster, record, poster_path, args)
                futures[future] = record["relative"]
            for index, future in enumerate(concurrent.futures.as_completed(futures), start=1):
                relative = futures[future]
                if not future.result():
                    failed.append(relative)
                    print(f"[{index}/{len(records)}] 海报失败：{relative}")
                elif index % 10 == 0 or index == len(records):
                    print(f"[{index}/{len(records)}] 海报完成")

    for relative in failed:
        poster_paths.pop(relative, None)

    database_path = write_index(root, records, poster_paths, args.tree_uri)
    print(f"视频：{len(records)} 个")
    print(f"海报：{len(poster_paths)} 张")
    if failed:
        print(f"海报失败：{len(failed)} 个，对应视频会使用默认封面")
    print(f"索引：{database_path}")
    print("把整个目录复制或保持在这块硬盘上，电视端选择该目录后即可导入。")


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(130)
