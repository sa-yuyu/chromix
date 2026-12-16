"""Separate healthy returns, confirmed connection replacement and natural reloads."""
from dataclasses import dataclass, asdict
import time

from regression.actions import script_probe
from regression.runner import Failure, Uncovered


@dataclass(frozen=True)
class State:
    scripts: int
    filters: int
    hidden: int
    script: int
    filter: int

    def require(self, count, hidden):
        if (self.scripts, self.filters) != (count, count):
            raise Uncovered(f'expected {count} managed; observed {self.scripts}/{self.filters}')
        if self.hidden != hidden:
            raise Failure('unexpected tab visibility')


def validate(before, current, mode, stage):
    for key in ('script', 'filter'):
        old, new = getattr(before, key), getattr(current, key)
        affected = mode in (key, 'both')
        if not old:
            raise Uncovered('no healthy baseline: ' + key)
        if not affected:
            if new != old:
                raise Failure('control connection changed: ' + key)
        elif stage == 'closed' or (stage == 'hidden' and key == 'script' and before.scripts >= 32):
            if new:
                raise Failure('expected disconnected: ' + key)
        elif not new or new == old:
            raise Failure('missing replacement: ' + key)


def exercise(ctx, adb, package, prefix, port, count, mode, activate, evidence):
    def read(n, stage, action='state'):
        raw = script_probe(adb, package, prefix[1:], port, f'recovery_{action}_{n}')
        if len(raw.split(':')) != 5 or not raw.replace(':','').isdigit():
            raise Uncovered('recovery probe unavailable')
        state = State(*map(int, raw.split(':')))
        ctx.event('connection', page=n, stage=stage, **asdict(state))
        state.require(count, stage != 'visible')
        return state

    # One simultaneous batch: all targets are still hidden when their connections close.
    pages = (1, 2)
    before = {n: read(n, 'baseline') for n in pages}
    for n in pages:
        validate(before[n], before[n], 'healthy', 'baseline')
    if mode != 'healthy':
        for n in pages:
            validate(before[n], read(n, 'closed', mode), mode, 'closed')
    time.sleep(2.5)
    for n in pages:
        validate(before[n], read(n, 'hidden'), mode, 'hidden')
    failures = []
    for n in pages:
        activate(n)
        end = time.monotonic()+8
        errors = []
        for offset in (0, 250, 750, 1500, 4000):
            try:
                stage = 'v1t'+str(offset)
                with evidence.changed:
                    evidence.changed.wait_for(lambda: all((n,stage,k) in evidence.replies
                        for k in ('visible','control','admanager','xhr')), max(0, end-time.monotonic()))
                    key = evidence.replies.get((n,stage,'visible'),{}).get('key')
                    resources = {k: [evidence.counts[n,key,k],evidence.replies.get((n,stage,k),{}).get('count'),
                                     evidence.replies.get((n,stage,k),{}).get('event')] for k in ('control','admanager')}
                    ctx.event('resources',page=n,offset=offset,resources=resources,
                              echo=evidence.counts[n,key,'echo'],xhr=evidence.replies.get((n,stage,'xhr'),{}).get('ok'),
                              same_document=evidence.replies.get((n,stage,'visible'),{}).get('doc') ==
                                            evidence.replies[n,'load','top']['doc'])
                timing = evidence.check(n, stage, True, True, wait=0)
                ctx.event('return', page=n, offset=offset, ms=timing, status='pass')
            except Failure as exc:
                errors.append(offset)
                failures.append(str(exc))
                ctx.event('return', page=n, offset=offset, status='fail', detail=str(exc))
        stable = next((t for t in (0,250,750,1500,4000) if not errors or t > max(errors)), None)
        ctx.event('recovery', page=n, first_pass=0 not in errors, stable_ms=stable)
        validate(before[n], read(n, 'visible'), mode, 'visible')
    if failures:
        raise Failure(failures[0])
