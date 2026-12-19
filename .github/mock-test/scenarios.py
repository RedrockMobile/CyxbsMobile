"""生成双端共用的用例顺序、时间范围与课表预期，保持请求数据不变。"""

import random
from collections import defaultdict


def make_plan(responses, seed):
    """仅打乱可独立清理的场景。同步用例跨进程，始终在最后执行。"""
    rng = random.Random(seed)
    order = ["courses", "todo", "affair"]
    rng.shuffle(order)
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
    plan = dict(seed=seed, order=order, slots=slots, weeks=weeks, current=current)
    print(f"UI seed={seed} 顺序={order} → offline → recover → merge 选区={slots}", flush=True)
    return plan
