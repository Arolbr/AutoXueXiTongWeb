# SuperStar Python 核心模块

本目录是 **SuperStar WebService** 的 Python 核心执行模块，已随 Web 项目整合在一起，**不再独立维护，也不需要单独克隆旧仓库**。

原独立仓库 `Arolbr/AutoXueXiTong` 已停止维护并归档；后续功能开发、问题修复和版本发布均以主仓库 [Arolbr/AutoXueXiTongWeb](https://github.com/Arolbr/AutoXueXiTongWeb) 为唯一入口。详细的项目架构、部署和管理说明请阅读仓库根目录的 [README](../README.md)。

## 模块职责

Python 侧负责真正执行课程任务，通过根目录的 [python-bridge/bridge.py](../python-bridge/bridge.py) 与 Java 后端通讯：

| 模块 | 职责 |
|---|---|
| `superstar/login.py` / `http.py` | 学习通登录、Cookie 会话、请求限速与重试 |
| `superstar/api.py` / `endpoints.py` | 课程、章节、任务点、测验等接口与页面解析 |
| `superstar/videoapi.py` | 视频/音频接口模式进度上报 |
| `superstar/browser.py` | Chrome + CDP 浏览器自动化（真实播放、文档阅读、验证码/弹层处理等） |
| `superstar/parallel.py` / `runner.py` / `tasks.py` | 多泳道并行调度（视频 / 文档 / 章测 / 作业）与结果汇总 |
| `superstar/quiz.py` / `homework.py` | 章节测验、作业的取题、作答、复查、填答与提交 |
| `superstar/fontmap.py` / `ocr.py` / `vision.py` | 字体混淆 `font-cxsecret` 反混淆、OCR 兜底、图题识别 |
| `superstar/ai.py` / `review.py` | AI 作答、独立复核与投票制复查（选择/判断/填空/简答/论述全题型覆盖） |
| `superstar/captcha.py` / `faceapi.py` | 验证码识别与人工兜底、人脸/扫码核验交互 |

## 与 Web 后端的协作方式

1. Java 后端为每个任务启动独立的 Python 子进程：

   ```text
   python -X utf8 python-bridge/bridge.py
   ```

2. 后端通过环境变量指定核心目录与桥接脚本，例如：

   ```text
   SUPERSTAR_HOME=<仓库根目录>/python-core
   SUPERSTAR_PROFILE=chrome-profile-<taskId>-<timestamp>
   ```

3. 两者通过 `stdin/stdout` 的 JSONL 协议通讯（`start` / `stop` / `check` / `progress` 等命令与日志/进度/任务事件），协议详见 [docs/PROTOCOL.md](../docs/PROTOCOL.md)。

4. 用户配置（账号、学习通 Cookie、课程、AI Key、高级选项）由 Java 侧持久化到 MySQL，在启动任务时拼成 INI 文本通过桥接协议传入，**不需要手动维护 `config.ini`**。`config.example.ini` 仅作为字段参考与独立调试样例保留。

## 环境依赖

- Python 3.11+
- Python 依赖（在仓库根目录执行）：

  ```bash
  python -m pip install -r python-core/requirements.txt
  ```

  主要包括 `requests`、`lxml`、`rich`、`websocket-client`、`Pillow`、`numpy`、`cryptography`、OCR/字体反混淆相关依赖等。

- Chrome / Chromium / Edge（浏览器自动化与真实播放使用）
- 运行时产物（日志、Cookie 缓存、浏览器 profile、答题草稿、SQLite 题库等）默认写入 `python-core/data/`，均已被 `.gitignore` 排除，不会提交到仓库。

## 开发与调试

以下命令供开发排查使用；正常使用请直接启动 Web 服务（见根目录 README）：

```bash
cd python-core
python -m superstar show-config              # 查看生效配置（脱敏）
python -m superstar chapters --course 233:667
python -m superstar run --only video,quiz    # 只跑部分板块（需先准备调试用 config.ini）
python tools/selftest.py                     # 离线自测
python -m unittest discover -s tests -v      # 单元测试
```

> 旧版独立入口 `run.bat` / `update.bat` 仅作为历史文件保留，**不是 Web 版本的启动或更新方式**。更新代码请通过主仓库的 Git / GitHub Releases，部署和运行请使用根目录的构建脚本或 `dist` 便携包中的启动脚本。

## 文档索引

| 文档 | 内容 |
|---|---|
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 模块职责、任务执行引擎、异常体系、日志与数据模型 |
| [docs/CHANGELOG.md](docs/CHANGELOG.md) | 核心模块版本历史 |
| [docs/DEVLOG.md](docs/DEVLOG.md) | 历史实测记录与踩坑过程（部分内容沿用旧独立版表述，以当前主仓库文档为准） |
| [docs/TESTING.md](docs/TESTING.md) | 自动化测试说明 |
| [config.example.ini](config.example.ini) | 配置项样例（Web 版配置由后端数据库管理） |

## 许可证

本模块与主项目一样采用 [GNU Affero General Public License v3.0（AGPL-3.0）](../LICENSE) 开源协议，详见根目录 [LICENSE](../LICENSE)。
