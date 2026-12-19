"""仅在临时后端内模拟日程接口的版本、离线和另一台设备的写入。"""

import threading
import time


class Schedules:
    """每次运行独享一份远端状态，App 重启时保留。"""

    def __init__(self):
        self.lock = threading.Lock()
        self.records = {}
        self.offline = False
        self.failed_writes = 0

    def control(self, action):
        """断开日程服务或恢复，并给测试进程返回服务端实际收到的数据。"""
        with self.lock:
            if action == "offline":
                self.offline = True
                self.failed_writes = 0
            elif action == "online":
                self.offline = False
            elif action == "remote":
                # 在 App 不知情时修改备注。下一次本地标题更新不能覆盖该字段。
                record, = self.records.values()
                record["version"] += 1
                record["description"] = dict(data="RemoteNote", modifiedAt=time.time_ns() // 1_000_000)
            elif action != "state":
                raise ValueError(action)
            return dict(failed=self.failed_writes, records=list(self.records.values()))

    def respond(self, request, sync):
        """按请求顺序分别返回 confirmed、upsert 和 delete 结果，避免客户端错误匹配。"""
        with self.lock:
            if self.offline:
                if request["schedules"]["upserts"] or request["schedules"]["deletes"]:
                    self.failed_writes += 1
                return 503, {"info": "测试期间日程服务不可用"}
            data = {}
            for name in ("categories", "schedules", "occurrenceAdjustments"):
                part = request[name]
                if name != "schedules" and any(part.values()):
                    raise ValueError(f"测试尚未配置 {name} 资源")
                result = {"upsertResults": [], "deleteResults": []}
                if sync:
                    result.update(confirmedResults=[], discoveredResults=[])
                if name == "schedules":
                    self.apply(part, result, sync)
                data[name] = result
            return 200, {"status": 10000, "info": "success", "data": data}

    def apply(self, part, result, sync):
        """比较字段修改时间，未修改的字段保留远端值。只处理用例实际写入的日程类型。"""
        if sync:
            known = {row["id"] for rows in part.values() for row in rows}
            for item in part["confirmed"]:
                saved = self.records.get(item["id"])
                reply = dict(id=item["id"], result="CONFIRMED")
                if not saved:
                    reply["result"] = "DELETED"
                elif saved["version"] != item["version"]:
                    reply.update(result="CHANGED", resource=saved)
                result["confirmedResults"].append(reply)
            result["discoveredResults"] = [v for k, v in self.records.items() if k not in known]
        for row in part["upserts"]:
            old = self.records.get(row["id"], {})
            saved = dict(row, version=old.get("version", 0) + 1)
            for field, value in old.items():
                if isinstance(value, dict) and value["modifiedAt"] > row[field]["modifiedAt"]:
                    saved[field] = value
            self.records[row["id"]] = saved
            result["upsertResults"].append(dict(result="SUCCESS", resource=saved))
        for row in part["deletes"]:
            self.records.pop(row["id"], None)
            result["deleteResults"].append(dict(id=row["id"], result="SUCCESS"))
