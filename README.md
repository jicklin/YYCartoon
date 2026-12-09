# 呦呦剧场

给马呦呦定制的 Android TV 本地动画片播放器，不依赖腾讯视频会员和投屏。

## 已有功能

- 小猪问候：进入首页时自动挥手打招呼；两集之间开启休息时，小猪会换着提示伸懒腰、看远处等，不用按键。
- 三层片库：第一层文件夹是动画名，第二层是季，第三层是具体视频。
- 视频来源：支持 U 盘、移动硬盘或本机媒体库；系统缺少目录选择器时自动改读媒体库。
- U 盘索引：首次扫描会在所选目录根生成 `.yycartoon-index.db`，下次启动直接读取索引。
- 选集播放：从选中集开始按顺序连播，同一动画按季衔接。若各季是 `小猪佩奇1`、`小猪佩奇2` 这样的平级文件夹，选择它们的上一级目录也可跨季连播。
- 继续播放：首页可从上次播放位置继续；中断的集每 5 秒保存一次进度。
- 播放控制：左右键快进/后退 10 秒，确认键暂停/继续；1.8 秒内按两次返回键会保存进度并回到选片页面。
- 字幕：优先选择可用的中文字幕，也能播放其他内嵌字幕；播放中按遥控器上键开关。
- 每日额度：默认每天最多 4 集，可调 1-12 集；集间休息会显示并播报今日剩余集数，额度用完会提示「今天的约定完成啦」并停止连播。
- 观看记录：完整看完的集显示 `✓`，有断点的集显示 `▶`。
- 家长中心：设置 4-6 位密码，管理每日额度、重建索引、重置当天额度、清空记录和断点。
- 文件排序：按自然数字排序，`第2集` 会排在 `第10集` 前面。

## U 盘/移动硬盘目录

选择 `Cartoons` 这个总目录：

```text
Cartoons/
  小猪佩奇/
    第1季/
      第01集.mp4
      第02集.mp4
    第2季/
      第01集.mp4
  熊出没/
    第1季/
      第01集.mp4
      第02集.mp4
```

- 第一层：动画名
- 第二层：季名
- 第三层：视频文件
- 支持更深子目录，但仍按第二层的季归组。
- 支持扩展名：`mp4`、`mkv`、`avi`、`mov`、`webm`、`m4v`、`3gp`、`ts`。
- 外挂字幕和视频放在同一目录，例如 `第01集.mp4` 配 `第01集.srt` 或 `第01集.zh.srt`。支持 `srt`、`vtt`、`ass`、`ssa`、`ttml`，SRT 建议用 UTF-8 保存。无法选择目录、只能用系统媒体库的电视可能无法读取外挂字幕，此时可使用带内嵌字幕的视频。

## 电脑预生成海报墙和索引

电视性能较弱时，建议在电脑上完成扫描和抽帧。脚本会在硬盘根目录生成：

- `.yycartoon-index.db`：电视直接读取的 SQLite 索引。
- `.yycartoon-posters/`：每个视频一张 480×270 JPEG 海报。

电脑需要 Python 3 和 ffmpeg；macOS 可安装：

```bash
brew install ffmpeg
```

假设移动硬盘的动画片根目录是 `/Volumes/移动硬盘/Cartoons`：

```bash
python3 tools/generate_cartoon_library.py "/Volumes/移动硬盘/Cartoons"
```

常用参数：

```bash
python3 tools/generate_cartoon_library.py "/Volumes/移动硬盘/Cartoons" --workers 8
python3 tools/generate_cartoon_library.py "/Volumes/移动硬盘/Cartoons" --overwrite-posters
python3 tools/generate_cartoon_library.py "/Volumes/移动硬盘/Cartoons" --clean-posters
```

- 新增视频后重新运行同一命令；默认已有海报不会重复生成。
- `--workers 8` 表示电脑并发抽取 8 张海报，速度更快。
- `--overwrite-posters` 强制重新生成所有海报。
- `--clean-posters` 清理不再被视频引用的旧海报。
- 不要只复制 `.yycartoon-index.db`；海报目录必须和视频一起留在硬盘中。
- 电视上选择同一个动画片根目录后，会导入索引并显示真实海报。手机或电视重建索引也会尽量保留这些海报。

## 安装

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Android TV 首页会显示“呦呦剧场”的电视横幅图标。

## 模拟器测试

```bash
adb shell mkdir -p /sdcard/Movies/Cartoons/小猪佩奇/第1季
adb push /path/to/video.mp4 "/sdcard/Movies/Cartoons/小猪佩奇/第1季/"
adb shell cmd media_scanner scan /sdcard/Movies
```

如果模拟器提示没有目录选择器，App 会自动申请读取视频权限并读取本机媒体库。若 `adb push` 后仍提示没有视频，查询并发布 pending 文件：

```bash
adb shell content query --uri content://media/external_primary/video/media --projection _id:_display_name:is_pending
adb shell content update --uri content://media/external_primary/video/media/实际ID --bind is_pending:i:0
```

## 家长中心

1. 首次点击“家长中心”设置 4-6 位数字密码；建议家长先设置，再交给小朋友。
2. “每日最多集数”默认 4 集，可调 1-12 集。
3. “重置今日观看额度”只重置当天计数，不删除观看记录。
4. “清空观看记录和断点”会删除全部已看标记和播放进度。
5. “重建视频索引”在 U 盘新增、删除或改名视频后使用。
6. 密码遗忘只能清除应用数据或卸载重装。

## 语音

小猪问候、剩余集数和额度用完的提示使用内置音频，跟随电视媒体音量，无需联网、麦克风或中文语音包。含片名的播放提示仍使用系统 TTS；没有中文语音时只显示文字。
