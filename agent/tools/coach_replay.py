"""Offline reader for coach-replay.sql (mysql --batch, with headers)."""
import argparse
import csv
import json
import sys
from collections import deque

FIELDS = ("task_id action status protocol basis reason model input_tokens output_tokens "
          "reserved_micro actual_micro effective duration_ms access_ms execution_ms delivery_ms run_outcome").split()


def replay(rows, task):
    if rows.fieldnames != FIELDS:
        raise ValueError("unexpected snapshot format")
    unpriced = False
    boundaries = deque([0], maxlen=1001)
    seen = set()
    events = []
    effective = total = unconfirmed = peak = 0
    for row in rows:
        if None in row or None in row.values() or row['task_id'] in seen:
            raise ValueError("incomplete or repeated task")
        seen.add(row['task_id'])
        event = {key: None if value == "NULL" else value for key, value in row.items()}
        if not task or event['task_id'] == task:
            events.append(event)
        reserve = int(event['reserved_micro'])
        actual = event['actual_micro']
        unpriced |= actual is None and event['basis'] in ('OLLAMA_CLOUD', 'UNCONFIRMED')
        cost = reserve if actual is None else int(actual)
        valid = int(event['effective'])
        if reserve < 0 or not 0 <= cost <= reserve or valid not in (0, 1):
            raise ValueError("invalid settlement")
        if valid and (event['status'] != 'DONE' or event['action'] == 'RUN'):
            raise ValueError("invalid delivery")
        total += cost
        unconfirmed += actual is None
        if valid:
            effective += 1
            boundaries.append(total)
        peak = max(peak, total - boundaries[0])
    if task and not events:
        raise ValueError("unknown task")
    return dict(events=events, effective=effective, totalMicro=None if unpriced else total,
                unconfirmed=unconfirmed, peakMicro=None if unpriced else peak, fullWindow=effective >= 1000)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--task')
    args = parser.parse_args()
    report = replay(csv.DictReader(sys.stdin, delimiter='\t'), args.task)
    print(json.dumps(report))
    if report['peakMicro'] is None:
        sys.exit(3)
    sys.exit(2 if report['peakMicro'] > 1_000_000 else 0)
