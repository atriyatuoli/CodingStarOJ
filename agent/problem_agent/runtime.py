import json

from .context import LESSONS
from .domain import TransitionDenied, replay
from .infrastructure.mysql import TaskStore


SCRIPTED_PRIMARY = """#include <cstdlib>
#include <iostream>
int main() {
    int n;
    if (!(std::cin >> n)) return 1;
    long long sum = 0, answer = 0;
    for (int i = 0; i < n; ++i) {
        long long x;
        if (!(std::cin >> x)) return 1;
        sum += x;
        answer += std::abs(sum);
    }
    std::cout << answer << '\\n';
}
"""


class ProblemAgent:
    def __init__(self, store=None, *, owner=""):
        self.store = store or TaskStore()
        self.owner = owner

    def _replay(self, cur, task_id, *, lock=False):
        root_id, events = self.store.load(cur, self.owner, task_id, lock=lock)
        return replay(task_id, root_id, events)

    def create(self, request_key: str, requirement: str) -> dict:
        if not request_key.strip() or len(request_key.encode()) > 512 or not requirement.strip():
            raise ValueError("Invalid request key or requirement")
        with self.store.transaction() as cur:
            task_id = self.store.create(cur, self.owner, request_key, requirement)
            return self._replay(cur, task_id)[-1]

    def history(self, task_id: str):
        with self.store.transaction() as cur:
            return self._replay(cur, task_id)

    def show(self, task_id: str) -> dict:
        return self.history(task_id)[-1]

    def timeline(self, task_id: str):
        from .progress import timeline
        return timeline(self.history(task_id))

    def approve_lessons(self, task_id):
        """Only promote bounded templates tied to a recovered failure."""
        with self.store.transaction() as cur:
            history = self._replay(cur, task_id, lock=True)
            state = history[-1]
            codes = sorted({event["last_action"] for event in history} & LESSONS.keys())
            if not codes or state["candidate"]["phase"] != "MODEL" or not state["sample_passed"]:
                raise TransitionDenied(state)
            if state["last_action"] != "LESSON_APPROVED":
                cur.execute("""INSERT INTO events(task_id,sequence,action,source)
                               VALUES (%s,%s,'LESSON_APPROVED',%s)""",
                            (task_id, state["sequence"] + 1, json.dumps(codes)))
            return codes

    def lessons(self):
        with self.store.transaction() as cur:
            cur.execute("""SELECT DISTINCT e.source FROM events e JOIN tasks t ON t.id=e.task_id
                           WHERE t.owner=%s AND e.action='LESSON_APPROVED' LIMIT 8""", (self.owner,))
            return sorted({key for row in cur.fetchall() for key in json.loads(row[0]) if key in LESSONS})

    def write_scripted(self, task_id: str) -> dict:
        with self.store.transaction() as cur:
            state = self._replay(cur, task_id, lock=True)[-1]
            if "write" not in state["allowed_actions"]:
                return state
            self.store.write_primary(cur, task_id, state["sequence"] + 1, SCRIPTED_PRIMARY)
            return self._replay(cur, task_id)[-1]

    def check_verification_request(self, task_id: str) -> dict:
        state = self.show(task_id)
        if state["candidate"]["phase"] != "AUTHORING" or state["missing"]:
            raise TransitionDenied(state)
        return state
