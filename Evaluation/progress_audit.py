"""Validate/render the manually reviewed competition inventory, never certify features.

No network, subprocess, provider, model or database access. Source hashes describe
one code snapshot. Ignored local reports are optional unless explicitly required.
An existing path is an evidence locator, not proof that a requirement is complete.
"""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import sys

SCHEMA = "fragpicker-competition-progress/v1"
STATES = {"V", "C", "P", "M", "E"}
PRIORITIES = {"P0", "P1", "P2"}
ROOT = Path(__file__).resolve().parents[1]


class InvalidAudit(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise InvalidAudit(message)


def pairs(items):
    result = {}
    for key, value in items:
        require(key not in result, "duplicate JSON field")
        result[key] = value
    return result


def load(path):
    return json.loads(Path(path).read_text(encoding="utf-8"), object_pairs_hook=pairs,
                      parse_constant=lambda value: (_ for _ in ()).throw(InvalidAudit("nonfinite JSON")))


def relative(value, *, proof=False):
    require(isinstance(value, str) and value and "\\" not in value and ":" not in value,
            "expected repository-relative path")
    p = PurePosixPath(value)
    require(not p.is_absolute() and ".." not in p.parts and p.as_posix() == value, "unsafe evidence path")
    require(not any(part in {".env", "run.env", "account-private.json"} or "private" in part.lower()
                    for part in p.parts), "private configuration/trace is not public audit evidence")
    if proof:
        require(p.parts[0] == ".fragpicker-runtime" and p.name == "VERIFICATION.txt",
                "local proof must be a verification report, not credentials or raw traces")
    else:
        require(p.parts[0] != ".fragpicker-runtime", "ignored report cannot be a source locator")
    return p


def text(value):
    return isinstance(value, str) and bool(value.strip()) and "\x00" not in value


def digest(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def validate(data):
    require(isinstance(data, dict) and data.get("schema") == SCHEMA, "unsupported audit schema")
    require(data.get("fullGoalComplete") is False, "this limited-scope inventory is not a completion certificate")
    require(re.fullmatch(r"[a-f0-9]{40}", str(data.get("basisCommit", ""))) is not None, "missing code snapshot")
    require(text(data.get("auditedAt")) and text(data.get("scope")), "missing audit context")
    labels = data.get("stateLabels", {})
    require(isinstance(labels, dict) and set(labels) == STATES and all(text(v) for v in labels.values()),
            "incomplete state vocabulary")
    stages = data.get("stages", {})
    require(isinstance(stages, dict) and set(stages) == {f"{n:02d}" for n in range(14)},
            "all 12 stages, comprehensive delivery and cross-cutting scope required")
    require(all(text(v) for v in stages.values()), "missing stage title")
    evidence = data.get("evidence", {})
    require(isinstance(evidence, dict) and evidence, "missing evidence locators")
    for path, entry in evidence.items():
        relative(path)
        require(isinstance(entry, dict) and entry.get("kind") in {"file", "directory"}, "invalid evidence kind")
        require(digest(entry.get("sha256")) if entry["kind"] == "file" else entry.get("sha256") is None,
                "invalid source snapshot digest")
    proofs = data.get("proofs", {})
    require(isinstance(proofs, dict), "invalid proof registry")
    for key, entry in proofs.items():
        require(text(key) and isinstance(entry, dict), "invalid proof entry")
        relative(entry.get("path"), proof=True)
        require(digest(entry.get("sha256")) and entry.get("portable") is False and text(entry.get("scope")),
                "local report requires digest and explicit limited scope")
    rows = data.get("requirements", [])
    require(isinstance(rows, list) and len(rows) >= 100, "inventory must not replace the full plan with a small subset")
    ids, covered, used = set(), set(), set()
    for row in rows:
        require(isinstance(row, dict), "invalid requirement")
        ident, stage = row.get("id"), row.get("stage")
        require(isinstance(ident, str) and re.fullmatch(r"[0-9]{2}-[0-9]{2}", ident) is not None
                and ident.startswith(str(stage) + "-") and ident not in ids and stage in stages,
                "duplicate/invalid requirement id")
        ids.add(ident); covered.add(stage)
        require(row.get("state") in STATES and row.get("priority") in PRIORITIES, "invalid state or priority")
        require(all(text(row.get(k)) for k in ("title", "notes", "acceptanceNeeded")), "missing manual assessment")
        checks = row.get("checks")
        require(isinstance(checks, list) and checks and all(text(x) for x in checks)
                and len(checks) == len(set(checks)), "missing/duplicate explicit subchecks")
        locators = row.get("evidence")
        require(isinstance(locators, list) and len(locators) == len(set(locators))
                and all(p in evidence for p in locators), "unregistered evidence locator")
        used.update(locators)
        refs = row.get("proofRefs")
        require(isinstance(refs, list) and len(refs) == len(set(refs)) and all(p in proofs for p in refs),
                "unregistered local proof")
        if row["state"] == "V":
            require(refs and any(evidence[p]["kind"] == "file" for p in locators),
                    "limited verified claim needs a report and file source, not directory existence")
        if row["state"] == "M":
            require(not refs, "missing implementation cannot claim real validation")
    require(covered == set(stages), "stage omitted")
    require(used == set(evidence), "unreferenced evidence can conceal stale scope")
    table = data.get("tableNameAudit", {})
    require(isinstance(table, dict), "invalid table audit")
    expected, present, missing = table.get("expected"), table.get("present"), table.get("notFound")
    require(isinstance(expected, list) and len(expected) == len(set(expected)) and len(expected) >= 26
            and isinstance(present, dict) and isinstance(missing, list)
            and set(present).isdisjoint(missing) and set(expected) == set(present) | set(missing), "invalid table coverage partition")
    for p in present.values():
        relative(p)
    return data


def contained(root, path):
    result = (root / path).resolve()
    require(result.is_relative_to(root.resolve()), "evidence resolves outside workspace")
    return result


def inspect(data, root=ROOT, *, strict_local=False):
    """Report changes; never turn file existence, green checks or missing proofs into acceptance."""
    source_missing, source_changed, proof_missing, proof_changed = [], [], [], []
    for path, entry in data["evidence"].items():
        p = contained(root, path)
        if not p.exists():
            source_missing.append(path)
        elif entry["kind"] == "file" and (not p.is_file() or hashlib.sha256(p.read_bytes()).hexdigest() != entry["sha256"]):
            source_changed.append(path)
        elif entry["kind"] == "directory" and not p.is_dir():
            source_changed.append(path)
    for key, entry in data["proofs"].items():
        p = contained(root, entry["path"])
        if not p.is_file():
            proof_missing.append(key)
        elif hashlib.sha256(p.read_bytes()).hexdigest() != entry["sha256"]:
            proof_changed.append(key)
    require(not source_missing and not source_changed, "source snapshot stale/missing; review inventory, do not auto-mark complete")
    require(not proof_changed, "local proof changed; review its scope again")
    if strict_local:
        require(not proof_missing, "strict local verification reports are missing")
    return {"sourceLocators": len(data["evidence"]),
            "sourceFileSnapshots": sum(e["kind"] == "file" for e in data["evidence"].values()),
            "directoryLocators": sum(e["kind"] == "directory" for e in data["evidence"].values()), "localReportsPresent": len(data["proofs"]) - len(proof_missing),
            "localReportsMissing": proof_missing, "fullGoalComplete": False}


def summary(data):
    counts = Counter(r["state"] for r in data["requirements"])
    return {"bundles": len(data["requirements"]), "subchecks": sum(len(r["checks"]) for r in data["requirements"]),
            "states": {s: counts[s] for s in ("V", "C", "P", "M", "E")}, "fullGoalComplete": False}


def safe_cell(s):
    return str(s).replace("|", "\\|").replace("\r", " ").replace("\n", " ")


def render(data):
    stats = summary(data)
    lines = ["# 拾片 · 完整参赛计划进度与缺口审计", "",
             f"代码基线：`{data['basisCommit']}`；审计时间：{data['auditedAt']}。", "",
             "**完整计划尚未完成。** 本表是需求清点，不是完成证明；不按文件数、代码行数或测试数量算完成率。", "",
             f"共 **{stats['bundles']} 个需求组、{stats['subchecks']} 个检查点**。检查点包含跨模块复用和重复，不是独立功能数；组大小不同，以下数量不等于开发工日或完成百分比。", "",
             "| 状态 | 需求组 | 含义 |", "|---|---:|---|"]
    for s, n in stats["states"].items():
        lines.append(f"| {s} | {n} | {data['stateLabels'][s]} |")
    lines += ["", "V 仅承认报告所述当前样例/环境，不把单视频、夹具、跳过或绿色检查扩展成全库质量、正式部署或用户学习效果。C 不保证该组全部子项已实现，只说明已找到主体/线索，仍需按检查点核定。P/M/E 均未达到该组最终要求。",
              "", "## 核心优先的下一步", "",
              "1. 继续核心找回体验：扩展片段关键帧及平台/专题过滤的真实样本验收，补融合后CPU重排序与完整切块策略。",
              "2. 完成无解说 Excel / 代码录屏真实视觉验收；已异步请求用户补充样例，不用模拟视频冒充真实验收。",
              "3. 补齐离线视频片段资源与播放、自动增量更新，然后执行完整飞行模式闭环。",
              "4. 核验主动学习/观点/去重在真实资料上的闭环；当前模块夹具不等于真实模型质量。",
              "5. 完成部署备份恢复、最新全量回归、100视频200题人工独立评测、五路消融、12～20人真实实验。",
              "6. 语音、播客、PDF/APKG及其他导出、报告时间线/海报、星图装饰和完整比赛材料按优先级续做；可延期不等于已完成或已从最终范围删除。",
              "", "## 分阶段总览", "", "| 阶段 | V | C | P | M | E |", "|---|---:|---:|---:|---:|---:|"]
    for stage, title in data["stages"].items():
        c = Counter(r["state"] for r in data["requirements"] if r["stage"] == stage)
        lines.append(f"| {stage} {title} | " + " | ".join(str(c[s]) for s in ("V", "C", "P", "M", "E")) + " |")
    lines += ["", "## 全部需求组（完成与未完成均保留）", "",
              "检查点包含原计划中的功能、约束、验收和交付物；不把具名表/工具枚举的存在直接算业务通过。优先级 P0=核心闭环/可信/数据/验收，P1=参赛主要能力，P2=可后置扩展和装饰。", ""]
    for stage, title in data["stages"].items():
        lines += [f"### {stage} {title}", "", "| 编号/优先级 | 需求及检查点 | 状态、事实与下一验收 |", "|---|---|---|"]
        for row in data["requirements"]:
            if row["stage"] != stage:
                continue
            evidence = "、".join(f"[{Path(p).name}](../{p})" for p in row["evidence"])
            detail = f"**{row['title']}**<br>" + "；".join(row["checks"])
            status = f"**{row['state']}** {row['notes']}<br>待验收：{row['acceptanceNeeded']}<br>定位：{evidence}"
            if row["proofRefs"]:
                status += "<br>限定报告：" + "、".join(row["proofRefs"])
            lines.append(f"| {row['id']} / {row['priority']} | {safe_cell(detail)} | {safe_cell(status)} |")
        lines.append("")
    lines += ["## 证据边界与复核方式", "",
              "- 主要源码/测试定位和快照摘要位于 [机器可读清单](competition-progress.json)。目录只说明存在，不证明语义实现；旧测试文件存在不代表当前已运行，条件跳过不代表真实联调通过。",
              "- 本次审计不启动服务、不提交视频、不调用模型、不迁移或写生产数据库；局部真实结果引用过去已经观察的归档。",
              "- 以下验证报告仅保存在本机被 Git 忽略的运行目录。公开仓库不会携带它们；缺失时必须显示不可复查，不能当验证通过。路径禁止指向密钥、账号或原始私密日志。", ""]
    for key, p in data["proofs"].items():
        lines.append(f"- `{key}`：`{p['path']}`，SHA-256 `{p['sha256']}`；{p['scope']}。")
    lines += ["", "```powershell", "# 仅校验审计结构与源码快照；不证明功能完成", "python Evaluation/progress_audit.py --verify-snapshot",
              f"# 本机额外要求{len(data['proofs'])}份历史报告存在且哈希一致", "python Evaluation/progress_audit.py --verify-snapshot --strict-local-proofs",
              "# 纯生成Markdown到标准输出，供人工审阅diff；不修改状态", "python -X utf8 Evaluation/progress_audit.py --render", "```", "",
              "已记录文件或报告的字节变化会提示过期，需要人工复核内容/范围再更新清单；目录定位只检查存在，不覆盖目录内部新增/改动，仍需人工审阅。当前文件摘要对应本机字节快照，换行差异也会提示过期，并非语义差异判定。校验器绝不自动升级状态。正式完成审计必须逐项检查真实结果，而不是只跑本工具。", "",
              "## 数据表命名核对（不是功能判定）", "",
              f"提案 {len(data['tableNameAudit']['expected'])} 个主要表名中，迁移源码找到 {len(data['tableNameAudit']['present'])} 个。未找到：" + "、".join(f"`{x}`" for x in data["tableNameAudit"]["notFound"]) + "。",
              data["tableNameAudit"]["note"], "",
              "## 历史文档与当前交付", "",
              "[PROJECT_PLAN.md](PROJECT_PLAN.md) 保留首版历史，不能继续把其中“四页导航、云验证延后、视觉属于以后”当成当前状态。更晚模块说明可能部分更新了旧边界；判断顺序应为当前源码/实际执行证据、最新模块交付、旧阶段记录。",
              "最近已核验的核心故事：同一真实抖音视频 → 私有OSS/听悟/本地BGE/OCR → 模糊画面AI检索 → 已保存3张来源 → 61.600秒定位 → VideoView时钟推进 + PixelCopy真实Surface + 无遮挡全屏人工检查。仍只是单样例，不替代完整比赛验收。", ""]
    return "\n".join(lines)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog", type=Path, default=ROOT / "docs/competition-progress.json")
    parser.add_argument("--verify-snapshot", action="store_true")
    parser.add_argument("--strict-local-proofs", action="store_true")
    parser.add_argument("--render", action="store_true")
    args = parser.parse_args(argv)
    try:
        data = validate(load(args.catalog))
        result = summary(data)
        if args.verify_snapshot or args.strict_local_proofs:
            result["inspection"] = inspect(data, strict_local=args.strict_local_proofs)
        print(render(data) if args.render else json.dumps(result, ensure_ascii=False, sort_keys=True))
        return 0
    except (InvalidAudit, OSError, ValueError, TypeError, KeyError) as e:
        print("AUDIT_INVALID: " + str(e), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
