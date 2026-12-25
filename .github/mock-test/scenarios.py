"""定义双端测试分组，生成每次运行的时间范围与课表预期。"""

import random
from collections import defaultdict


# 每次运行只在开头做首次登录。同步跨进程保留本地数据，必须放在最后。
SUITES = {
    "courses": ["relogin", "courses"],
    "schedules": ["todo", "affair", "sync"],
}
SUITES["all"] = SUITES["courses"] + SUITES["schedules"]


def make_plan(responses, seed, suite):
    """日常 iOS CI 和本地默认串行跑全套，发版 CI 按组运行。随机种子只决定长按选区。"""
    rng = random.Random(seed)
    body = responses["POST /magipoke-jwzx/kebiao"]["body"]
    weeks = defaultdict(list)
    for item in body["data"]:
        # 按星期和实际节次比对，同名或同教室的多堂课不能用名称去重。
        for week in item["week"]:
            first = item["begin_lesson"]
            weeks[week].append({
                "label": item["course"] + "，" + item["classroom"],
                "day": "周" + "一二三四五六日"[item["hash_day"]],
                "first": first,
                "last": first + item["period"] - 1,
            })
    current = body["nowWeek"]
    occupied = {item["day"] for item in weeks[current]}
    # 在同一半天内拖动，避开可折叠的午间时段。两个用例各自创建、清理独立数据。
    slots = {}
    for case in ("affair", "offline"):
        first = rng.choice([1, 2, 3, 5, 6, 7])
        last = rng.randint(first + 1, 4 if first <= 3 else 8)
        slots[case] = dict(day=rng.choice(sorted({"周六", "周日"} - occupied)), first=first, last=last)
    plan = dict(seed=seed, cases=SUITES[suite], slots=slots, weeks=weeks, current=current)
    print(f"UI seed={seed} 分组={suite} 选区={slots}", flush=True)
    return plan
