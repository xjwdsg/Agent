# AI Skill 在线创建器 — 后端接口文档（前端对接用）

> 版本：v1.0 ｜ 后端基址：`http://localhost:8080`
> 页面：`car/src/components/User/createSkill.vue`（L1 元数据 / L2 核心指令 / L3 参考资料 三级结构）

---

## 1. 通用约定

| 项 | 值 |
|---|---|
| 基础地址 | `http://localhost:8080` |
| 鉴权方式 | Header `Authorization: <token>`（前端从 `localStorage.token` 读取，经 axios 发送） |
| 内容类型 | `application/json`（上传场景除外） |
| 统一响应体 | `{ "code": 200, "data": ..., "message": "..." }`，**`code === 200` 表示成功** |

前端统一判断逻辑：

- `res.data.code === 200` → 成功，展示 `res.data.message`，`data` 为业务数据
- `code === 401` 或 HTTP 状态码 401 → 未登录/登录过期，跳转登录页
- `code !== 200`（如 400/404/500） → 失败，展示 `res.data.message`（无则「操作失败，请稍后重试」）
- 请求异常（网络/HTTP 层） → 展示「网络请求失败：...」

---

## 2. 接口总览

| 方法 | 路径 | 说明 | 请求体 |
|---|---|---|---|
| POST | `/api/create-skill` | 创建 Skill | ✅ |
| GET | `/api/skills` | 查询当前用户的技能（目录树） | ❌ |
| GET | `/api/skill/{name}` | 查询单个技能详情 | ❌ |
| PUT | `/api/skill/{name}` | 更新技能（复用创建请求体） | ✅ |
| DELETE | `/api/skill/{name}` | 删除技能（软删除） | ❌ |

> 所有接口均需 `Authorization` 头；技能按用户隔离，`userId` 由后端从 token 解析，**请求体不需要也不接收 userId**。

---

## 3. 创建 Skill

### `POST /api/create-skill`

#### 请求体示例

```json
{
  "name": "code-reviewer",
  "parent_path": "team-a/backend",
  "description": "自动审查代码",
  "core_instructions": "# 技能说明\n当用户请求进行代码审查时，请……",
  "references": [ { "filename": "guide.md", "content": "<p>审查规范</p>" } ],
  "assets":     [ { "filename": "logo.png", "content": "……" } ],
  "scripts":    [ { "filename": "check.py", "content": "def check(code):\n    ..." } ]
}
```

#### 字段说明

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | ✅ | 技能名称，**用作目录名**。前端限制：必填、最长 60、不允许字符 `/ \ : * ? " < > \|` |
| `parent_path` | string | ⬜ | 上级文件夹（相对 `skills/`，多级用 `/` 分隔，如 `team-a/backend`；空字符串或**不传** = 根目录） |
| `description` | string | ✅ | 简短描述（元数据） |
| `core_instructions` | string | ✅ | SKILL.md 正文内容 |
| `references` | array | ⬜ | `references/` 目录下的文件 |
| `assets` | array | ⬜ | `assets/` 目录下的文件 |
| `scripts` | array | ⬜ | `scripts/` 目录下的文件 |

> `references`/`assets`/`scripts` 可为空数组或省略。

#### 文件项结构（三个分组相同）

```json
{ "filename": "check.py", "content": "……" }
```

- `filename`：文件名（含后缀），前端需先 `trim()`
- `content`：文件内容原文，语义按分组不同：
  - `references` / `assets`：wangeditor 富文本 **HTML 字符串**，或上传文件原文（FileReader 读为文本）
  - `scripts`：CodeMirror 代码编辑器 **纯文本代码**，或上传文件原文

#### 前端数据清洗规则（后端建议保持一致，但不依赖）

- 某行 `filename.trim()` 与 `content` 都为空 → 该行**不发送**
- `filename` 先 `trim()`
- 三个数组都可以是空数组

#### 成功响应

```json
{
  "code": 200,
  "data": { "path": "skills/team-a/backend/code-reviewer" },
  "message": "Skill 创建成功"
}
```

> 前端创建成功后渲染目录树；`data.path` 仅作展示/校验用，`message` 直接展示给用户。

#### 失败响应（业务失败返回非 200 code + message）

```json
{ "code": 400, "data": null, "message": "技能名称不能为空" }
{ "code": 400, "data": null, "message": "同名技能已存在" }
{ "code": 400, "data": null, "message": "名称不能包含 / \\ : * ? \" < > | 等非法字符" }
{ "code": 401, "data": null, "message": "未登录或登录已过期" }
```

---

## 4. 查询技能列表（目录树）

### `GET /api/skills`

返回**当前登录用户**已创建且未删除（`status=1`）的技能，按更新时间倒序，并按 `parent_path` 组装成**完整目录树**——可直接渲染到**文件级**：技能节点展开后能看到 `SKILL.md`、`references/`、`assets/`、`scripts/` 及其中的文件。

> 文件级信息来自 `skill_file` 清单表，后端**不读盘**；`data` 数组即树的根。

#### 成功响应

```json
{
  "code": 200,
  "data": [
    {
      "type": "folder",
      "name": "team-a",
      "path": "skills/team-a",
      "children": [
        {
          "type": "folder",
          "name": "backend",
          "path": "skills/team-a/backend",
          "children": [
            {
              "type": "skill",
              "name": "code-reviewer",
              "path": "skills/team-a/backend/code-reviewer",
              "description": "自动审查代码",
              "refCount": 1,
              "assetCount": 1,
              "scriptCount": 1,
              "updatedAt": "2026-08-11T10:00:00",
              "children": [
                { "type": "file", "name": "SKILL.md", "path": "skills/team-a/backend/code-reviewer/SKILL.md" },
                {
                  "type": "folder",
                  "name": "references",
                  "path": "skills/team-a/backend/code-reviewer/references",
                  "children": [
                    { "type": "file", "name": "guide.md", "path": "skills/team-a/backend/code-reviewer/references/guide.md" }
                  ]
                },
                {
                  "type": "folder",
                  "name": "assets",
                  "path": "skills/team-a/backend/code-reviewer/assets",
                  "children": [
                    { "type": "file", "name": "logo.png", "path": "skills/team-a/backend/code-reviewer/assets/logo.png" }
                  ]
                },
                {
                  "type": "folder",
                  "name": "scripts",
                  "path": "skills/team-a/backend/code-reviewer/scripts",
                  "children": [
                    { "type": "file", "name": "check.py", "path": "skills/team-a/backend/code-reviewer/scripts/check.py" }
                  ]
                }
              ]
            }
          ]
        }
      ]
    },
    {
      "type": "skill",
      "name": "sql-helper",
      "path": "skills/sql-helper",
      "description": "SQL 优化助手",
      "refCount": 0,
      "assetCount": 0,
      "scriptCount": 2,
      "updatedAt": "2026-08-11T09:30:00",
      "children": [
        { "type": "file", "name": "SKILL.md", "path": "skills/sql-helper/SKILL.md" },
        {
          "type": "folder",
          "name": "scripts",
          "path": "skills/sql-helper/scripts",
          "children": [
            { "type": "file", "name": "opt.py", "path": "skills/sql-helper/scripts/opt.py" },
            { "type": "file", "name": "check.sql", "path": "skills/sql-helper/scripts/check.sql" }
          ]
        }
      ]
    }
  ],
  "message": "获取成功"
}
```

#### 树节点字段说明

| 字段 | 说明 |
|---|---|
| `type` | `folder`（用户文件夹 / 分组文件夹，有 `children`）｜`skill`（技能，含内部文件结构）｜`file`（文件叶子） |
| `name` | 文件夹名 / 技能名 / 文件名 |
| `path` | 相对路径，`skills/...` 风格；技能即 `storagePath`，文件为 `storagePath/分组/文件名` |
| `description` | 仅 `skill` 节点有 |
| `refCount` / `assetCount` / `scriptCount` | 仅 `skill` 节点有，各分组文件数量（与展开的 `children` 一致） |
| `updatedAt` | 仅 `skill` 节点有，更新时间 |
| `children` | `folder` 与 `skill` 节点有（根节点即 `data` 数组本身）。`skill` 的 `children` 依次为 `SKILL.md` 文件 + `references` / `assets` / `scripts` 分组（分组内为文件叶子，**空分组不返回**） |

---

## 5. 查询技能详情

### `GET /api/skill/{name}`

#### 请求参数

| 参数 | 位置 | 必填 | 说明 |
|---|---|---|---|
| `name` | Path | ✅ | 技能名称（目录名） |
| `parentPath` | Query | ⬜ | 上级文件夹，默认 `""`（根目录）。技能在子目录时需带上，如 `team-a/backend` |

#### 成功响应

```json
{
  "code": 200,
  "data": {
    "id": 1,
    "parentPath": "team-a/backend",
    "name": "code-reviewer",
    "description": "自动审查代码",
    "coreInstructions": "# 技能说明\n当用户请求进行代码审查时，请……",
    "storagePath": "skills/team-a/backend/code-reviewer",
    "references": [ { "filename": "guide.md", "content": "<p>审查规范</p>" } ],
    "assets":     [ { "filename": "logo.png", "content": "……" } ],
    "scripts":    [ { "filename": "check.py", "content": "def check(code):\n    ..." } ]
  },
  "message": "获取成功"
}
```

#### 失败响应

```json
{ "code": 404, "data": null, "message": "技能不存在" }
```

---

## 6. 更新 Skill

### `PUT /api/skill/{name}`

复用「创建」的请求体（`SkillRequest`），重写 `SKILL.md` 与 references/assets/scripts 文件内容。

#### 请求参数

| 参数 | 位置 | 必填 | 说明 |
|---|---|---|---|
| `name` | Path | ✅ | 技能名称（作为定位键，**不可改**；改目录需先删后建） |
| `parentPath` | Query | ⬜ | 上级文件夹，默认 `""`，与创建时的 `parent_path` 保持一致 |

#### 请求体

与创建接口完全一致（`name` / `parent_path` / `description` / `core_instructions` / `references` / `assets` / `scripts`）。

#### 成功响应

```json
{
  "code": 200,
  "data": { "path": "skills/team-a/backend/code-reviewer" },
  "message": "Skill 更新成功"
}
```

#### 失败响应

```json
{ "code": 404, "data": null, "message": "技能不存在" }
```

---

## 7. 删除 Skill

### `DELETE /api/skill/{name}`

**软删除**：DB 中 `status` 置 0，列表不再展示。

#### 请求参数

| 参数 | 位置 | 必填 | 说明 |
|---|---|---|---|
| `name` | Path | ✅ | 技能名称 |
| `parentPath` | Query | ⬜ | 上级文件夹，默认 `""`，与创建时的 `parent_path` 保持一致 |

#### 成功响应

```json
{ "code": 200, "data": null, "message": "删除成功" }
```

#### 失败响应

```json
{ "code": 404, "data": null, "message": "技能不存在" }
```

---

## 8. 后端生成的目录结构（供参考）

```
skills/{parent_path}/{name}/
├── SKILL.md                ← core_instructions
├── references/
│     └── guide.md          ← references[].content
├── assets/
│     └── logo.png          ← assets[].content
└── scripts/
      └── check.py          ← scripts[].content
```

> 根目录（`skill.path`，如 `D:/workspace`）为后端配置，前端无需感知；接口返回的 `path` / `storagePath` 为 `skills/...` 相对路径，仅用于展示与定位。

---

## 9. 前端需与后端保持一致的校验规则

| 字段 | 规则 |
|---|---|
| `name` | 必填；最长 60；不允许 `/ \ : * ? " < > \|`；不允许为 `.` / `..` |
| `description` | 必填 |
| `core_instructions` | 必填 |
| `filename` | `trim()` 后非空；不允许 `/` `\` `..`，只允许普通文件名（含后缀） |
| `parent_path` | 可选；多级用 `/` 分隔；每级不允许 `/ \ : * ? " < > \|` 与 `..` |

> 请求体字段名为 **snake_case**：`core_instructions`、`parent_path`、`references`、`assets`、`scripts`。

---

## 10. 变更记录

| 日期 | 说明 |
|---|---|
| 2026-08-11 | 初版：创建/列表（目录树）/详情/更新/删除 五个接口 |
